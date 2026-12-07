"""Check the public HTTPS surface and exact OIDC issuer without credentials."""
import argparse
import json
import socket
import ssl
from urllib.error import HTTPError
from urllib.parse import urlsplit
from urllib.request import HTTPRedirectHandler, HTTPSHandler, Request, build_opener


class NoRedirects(HTTPRedirectHandler):
    def redirect_request(self, request, file, code, message, headers, new_url):
        return None


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("origin")
    parser.add_argument("--ca-file")
    parser.add_argument("--ipv4", action="store_true", help="Use IPv4 for readiness on the demo host.")
    args = parser.parse_args()
    url = urlsplit(args.origin)
    if url.scheme != "https" or not url.hostname or url.username or url.port or url.path or url.query or url.fragment:
        parser.error("use a bare HTTPS origin on the standard TLS port")
    if args.ipv4:
        resolve = socket.getaddrinfo

        def resolve_origin(host, port, family=0, type=0, proto=0, flags=0):
            if host == url.hostname:
                family = socket.AF_INET
            return resolve(host, port, family, type, proto, flags)

        socket.getaddrinfo = resolve_origin
    client = build_opener(NoRedirects(), HTTPSHandler(context=ssl.create_default_context(cafile=args.ca_file)))
    probe_headers = {"ngrok-skip-browser-warning": "1"} if url.hostname.endswith(
        (".ngrok-free.app", ".ngrok-free.dev")) else {}

    def check(path, expected):
        request = Request(args.origin + path, headers=probe_headers)
        try:
            with client.open(request, timeout=8) as response:
                status, body = response.status, response.read(262144)
                headers = response.headers
        except HTTPError as response:
            status, body, headers = response.code, b"", response.headers
            response.close()
        if status != expected:
            raise SystemExit(f"{path}: HTTP {status}, expected {expected}")
        print(f"{path}: HTTP {status}")
        return body, headers

    home, headers = check("/", 200)
    if b"<title>WarehouseOS</title>" not in home or "max-age=" not in headers.get("Strict-Transport-Security", ""):
        raise SystemExit("The WarehouseOS shell or HSTS header is missing.")
    health, _ = check("/actuator/health", 200)
    if json.loads(health).get("status") != "UP":
        raise SystemExit("Spring Boot is not healthy.")
    issuer = args.origin + "/realms/warehouseos"
    metadata, _ = check("/realms/warehouseos/.well-known/openid-configuration", 200)
    doc = json.loads(metadata)
    if doc.get("issuer") != issuer:
        raise SystemExit("Discovery issuer differs from the external HTTPS issuer.")
    for name in ("authorization_endpoint", "token_endpoint", "jwks_uri", "end_session_endpoint"):
        if not (doc.get(name) or "").startswith(issuer + "/protocol/openid-connect/"):
            raise SystemExit(f"Discovery exposed an unexpected {name}.")
    certs, _ = check("/realms/warehouseos/protocol/openid-connect/certs", 200)
    if not any(key.get("kty") == "RSA" and key.get("use") == "sig" for key in json.loads(certs).get("keys", [])):
        raise SystemExit("OIDC did not publish a signing key.")
    check("/api/v1/me", 401)
    for path in ("/admin/", "/realms/master/.well-known/openid-configuration",
                 "/internal/health", "/metrics", "/actuator/env", "/.env"):
        check(path, 404)


if __name__ == "__main__":
    main()
