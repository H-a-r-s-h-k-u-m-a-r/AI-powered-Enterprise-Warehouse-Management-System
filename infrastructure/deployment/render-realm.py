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
    parser.add_argument("--loopback-training", action="store_true")
    arguments = parser.parse_args()
    if arguments.loopback_training:
        if arguments.hostname != "127.0.0.1:18880":
            parser.error("training requires the dedicated loopback Caddy address")
        origin = "http://" + arguments.hostname
    elif not DNS_NAME.fullmatch(arguments.hostname):
        parser.error("supply a lowercase public DNS hostname without a protocol, port, or path")
    else:
        origin = "https://" + arguments.hostname
    source = Path(__file__).resolve().parent.parent / "keycloak" / "warehouseos-realm.json"
    realm = json.loads(source.read_text(encoding="utf-8"))
    realm["sslRequired"] = "external" if arguments.loopback_training else "all"
    [browser] = realm["clients"]
    browser["redirectUris"] = [origin + "/*"]
    browser["webOrigins"] = [origin]
    browser["attributes"]["post.logout.redirect.uris"] = origin + "/login"
    with arguments.output.open("x", encoding="utf-8", newline="\n") as out:
        json.dump(realm, out, indent=2)
        out.write("\n")


if __name__ == "__main__":
    main()
