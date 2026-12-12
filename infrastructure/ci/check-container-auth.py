"""Exercise the built Keycloak and Spring images through the built Caddy HTTPS gateway."""

import argparse
import base64
import hashlib
from html.parser import HTMLParser
from http.cookiejar import CookieJar
import json
import os
import secrets
import ssl
from urllib.error import HTTPError
from urllib.parse import parse_qs, urlencode, urljoin, urlsplit
from urllib.request import HTTPCookieProcessor, HTTPRedirectHandler, HTTPSHandler, Request, build_opener


class LoginForm(HTMLParser):
    action = None

    def handle_starttag(self, tag, attrs):
        fields = dict(attrs)
        if tag == "form" and fields.get("id") == "kc-form-login":
            self.action = fields.get("action")


class NoRedirects(HTTPRedirectHandler):
    def redirect_request(self, request, file, code, message, headers, new_url):
        return None


def request(client, url, expected, data=None, headers=None):
    encoded = urlencode(data).encode() if data is not None else None
    try:
        response = client.open(Request(url, data=encoded, headers=headers or {}), timeout=15)
    except HTTPError as error:
        response = error
    with response:
        if response.code != expected:
            raise SystemExit(f"{urlsplit(url).path}: HTTP {response.code}, expected {expected}")
        return response.read(262144), response.headers


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("origin")
    parser.add_argument("ca_file")
    args = parser.parse_args()

    issuer = args.origin + "/realms/warehouseos"
    protocol = issuer + "/protocol/openid-connect"
    redirect_uri = args.origin + "/login"
    client = build_opener(NoRedirects(), HTTPSHandler(context=ssl.create_default_context(cafile=args.ca_file)),
                          HTTPCookieProcessor(CookieJar()))
    client_id = "warehouseos-web"
    state = secrets.token_urlsafe(24)
    verifier = secrets.token_urlsafe(48)
    challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).decode().rstrip("=")
    authorization = protocol + "/auth?" + urlencode({
        "response_type": "code", "client_id": client_id, "redirect_uri": redirect_uri,
        "scope": "openid", "state": state, "code_challenge": challenge, "code_challenge_method": "S256",
    })

    page, _ = request(client, authorization, 200)
    form = LoginForm()
    form.feed(page.decode())
    action = urljoin(issuer, form.action or "")
    if b"WarehouseOS" not in page or not action.startswith(issuer + "/login-actions/authenticate?"):
        raise SystemExit("OIDC did not serve the branded same-origin sign-in form.")

    _, signed_in = request(client, action, 302, {
        "username": "ci-container-reviewer", "password": os.environ["WAREHOUSE_CI_OIDC_PASSWORD"],
    })
    callback = urlsplit(signed_in["Location"])
    if callback._replace(query="", fragment="").geturl() != redirect_uri:
        raise SystemExit("OIDC callback did not return to the approved HTTPS redirect.")
    result = parse_qs(callback.query)
    if result.get("state") != [state] or len(result.get("code", [])) != 1:
        raise SystemExit("OIDC callback omitted the expected authorization code or state.")
    token_json, _ = request(client, protocol + "/token", 200, {
        "grant_type": "authorization_code", "client_id": client_id, "redirect_uri": redirect_uri,
        "code": result["code"][0], "code_verifier": verifier,
    })
    token = json.loads(token_json)["access_token"]
    session, _ = request(client, args.origin + "/api/v1/me", 200, headers={"Authorization": f"Bearer {token}"})
    session = json.loads(session)
    if session.get("displayName") != "CI container reviewer" or session.get("grants") != []:
        raise SystemExit("Spring did not accept the signed isolated non-administrative identity.")
    request(client, args.origin + "/api/v1/iam/roles", 403, headers={"Authorization": f"Bearer {token}"})
    print("Branded Keycloak HTTPS sign-in, PKCE code exchange, Spring JWT acceptance and IAM denial passed.")


if __name__ == "__main__":
    main()
