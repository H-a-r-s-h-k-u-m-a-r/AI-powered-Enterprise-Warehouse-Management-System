"""Provision isolated signed test identities and write their credentials to a private shell file."""
import base64
import copy
import json
import os
from pathlib import Path
import secrets
import shlex
import sys
import urllib.parse
import urllib.request

ORIGIN = "http://127.0.0.1:8180"
WEB = "http://127.0.0.1:5174"
REALM = "warehouseos"
ISSUER = f"{ORIGIN}/realms/{REALM}"


def submit(path, data, admin=None):
    if isinstance(data, str):
        body = data.encode()
        content_type = "application/x-www-form-urlencoded"
    else:
        body = json.dumps(data).encode()
        content_type = "application/json"
    headers = {"Content-Type": content_type}
    if admin:
        headers["Authorization"] = f"Bearer {admin}"
    request = urllib.request.Request(ORIGIN + path, data=body, headers=headers)
    with urllib.request.urlopen(request, timeout=10) as response:
        result = response.read()
        return json.loads(result) if result else None


def issue(realm, client, **parameters):
    return submit(f"/realms/{realm}/protocol/openid-connect/token",
                  urllib.parse.urlencode({"client_id": client, **parameters}))["access_token"]


def subject(token):
    value = token.split(".")[1]
    return json.loads(base64.urlsafe_b64decode(value + "=" * (-len(value) % 4)))["sub"]


def main():
    admin_secret = os.environ["KC_BOOTSTRAP_ADMIN_PASSWORD"]
    master = issue("master", "admin-cli", grant_type="password", username="ci-bootstrap", password=admin_secret)
    source = Path(__file__).resolve().parent.parent / "keycloak" / "warehouseos-realm.json"
    realm = json.loads(source.read_text(encoding="utf-8"))
    browser = realm["clients"][0]
    browser["redirectUris"] = [WEB + "/*"]
    browser["webOrigins"] = [WEB]
    browser["attributes"]["post.logout.redirect.uris"] = WEB + "/login"
    browser["attributes"]["access.token.lifespan"] = "25"
    audience = browser["protocolMappers"]

    def password_client(name, lifetime, mappers):
        return {"clientId": name, "publicClient": True, "protocol": "openid-connect",
                "standardFlowEnabled": False, "directAccessGrantsEnabled": True,
                "protocolMappers": mappers, "attributes": {"access.token.lifespan": str(lifetime)}}

    worker_secret, sender_secret = secrets.token_hex(32), secrets.token_hex(32)
    password, viewer_password = secrets.token_hex(24), secrets.token_hex(24)
    realm["clients"] += [password_client("ci-test", 3600, audience),
                         password_client("ci-expired", 1, audience),
                         password_client("ci-wrong-audience", 3600, [])]
    for name, secret in (("ci-worker", worker_secret), ("ci-sender", sender_secret)):
        realm["clients"].append({"clientId": name, "protocol": "openid-connect", "secret": secret,
                                 "publicClient": False, "serviceAccountsEnabled": True,
                                 "standardFlowEnabled": False, "directAccessGrantsEnabled": False,
                                 "protocolMappers": audience})
    realm["users"] = [
        {"username": username, "enabled": True, "emailVerified": True,
         "firstName": "CI", "lastName": username, "email": f"{username}@example.invalid",
         "credentials": [{"type": "password", "value": value, "temporary": False}]}
        for username, value in (
            ("ci-admin", password), ("ci-viewer", viewer_password), ("ci-onboarding", secrets.token_hex(24))
        )
    ]
    submit("/admin/realms", realm, master)
    other = copy.deepcopy(realm)
    other.update(realm="warehouseos-ci-other", clients=[password_client("ci-test", 3600, audience)])
    submit("/admin/realms", other, master)

    def person(client, username="ci-admin", secret=password, realm_name=REALM):
        return issue(realm_name, client, grant_type="password", username=username, password=secret)

    admin = person("ci-test")
    viewer = person("ci-test", "ci-viewer", viewer_password)
    onboarding = urllib.request.Request(
        ORIGIN + "/admin/realms/warehouseos/users?username=ci-onboarding&exact=true",
        headers={"Authorization": "Bearer " + master})
    with urllib.request.urlopen(onboarding, timeout=10) as response:
        [onboarding_identity] = json.load(response)
    values = {
        "WAREHOUSE_OIDC_ISSUER": ISSUER,
        "WAREHOUSE_TEST_ADMIN_TOKEN": admin,
        "WAREHOUSE_TEST_ADMIN_SUBJECT": subject(admin),
        "WAREHOUSE_TEST_VIEWER_TOKEN": viewer,
        "WAREHOUSE_TEST_EXPIRED_TOKEN": person("ci-expired"),
        "WAREHOUSE_TEST_OTHER_AUDIENCE_TOKEN": person("ci-wrong-audience"),
        "WAREHOUSE_TEST_OTHER_ISSUER_TOKEN": person("ci-test", realm_name="warehouseos-ci-other"),
        "WAREHOUSE_E2E_USERNAME": "ci-admin", "WAREHOUSE_E2E_PASSWORD": password,
        "WAREHOUSE_E2E_VIEWER_USERNAME": "ci-viewer", "WAREHOUSE_E2E_VIEWER_PASSWORD": viewer_password,
        "WAREHOUSE_E2E_VIEWER_SUBJECT": subject(viewer),
        "WAREHOUSE_E2E_ONBOARDING_SUBJECT": onboarding_identity["id"],
        "WAREHOUSE_OPERATIONS_CLIENT_ID": "ci-worker", "WAREHOUSE_OPERATIONS_CLIENT_SECRET": worker_secret,
        "WAREHOUSE_TEST_SOURCE_CLIENT_ID": "ci-sender", "WAREHOUSE_TEST_SOURCE_CLIENT_SECRET": sender_secret,
    }
    for key, client, secret in (("WAREHOUSE_TEST_PROCESSOR_SUBJECT", "ci-worker", worker_secret),
                                ("WAREHOUSE_TEST_SOURCE_SUBJECT", "ci-sender", sender_secret)):
        values[key] = subject(issue(REALM, client, grant_type="client_credentials", client_secret=secret))
    descriptor = os.open(sys.argv[1], os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
    with os.fdopen(descriptor, "w", encoding="utf-8") as output:
        for key, value in values.items():
            output.write(f"export {key}={shlex.quote(value)}\n")


if __name__ == "__main__":
    main()
