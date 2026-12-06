"""Render the public, credential-free realm import for a specific HTTPS host."""
import argparse
import json
from pathlib import Path
import re

DNS_NAME = re.compile(r"(?=.{1,253}$)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z][a-z0-9-]{0,61}[a-z0-9]")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("hostname")
    parser.add_argument("output", type=Path)
    arguments = parser.parse_args()
    if not DNS_NAME.fullmatch(arguments.hostname):
        parser.error("supply a lowercase public DNS hostname without a protocol, port, or path")
    origin = "https://" + arguments.hostname
    source = Path(__file__).resolve().parent.parent / "keycloak" / "warehouseos-realm.json"
    realm = json.loads(source.read_text(encoding="utf-8"))
    realm["sslRequired"] = "all"
    [browser] = realm["clients"]
    browser["redirectUris"] = [origin + "/*"]
    browser["webOrigins"] = [origin]
    browser["attributes"]["post.logout.redirect.uris"] = origin + "/login"
    with arguments.output.open("x", encoding="utf-8", newline="\n") as out:
        json.dump(realm, out, indent=2)
        out.write("\n")


if __name__ == "__main__":
    main()
