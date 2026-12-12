"""Run an HTTPS demo backed by a dedicated Windows PostgreSQL cluster."""
import argparse
import csv
from datetime import datetime
import hashlib
from ipaddress import IPv4Address
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import socket
import subprocess
import sys
from threading import Thread
import time
from urllib.error import HTTPError, URLError
from urllib.parse import urlencode, urlsplit
from urllib.request import Request, urlopen
from zipfile import ZipFile

HERE = Path(__file__).resolve().parent
REPO = HERE.parent.parent
PORTS = {"edge": 18880, "backend": 18881, "identity": 18882, "ai": 18883, "postgres": 18884}
PRIVATE_PREFIXES = ("WAREHOUSE_", "PG", "KC_", "NGROK_", "VITE_", "SPRING_", "JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS")
NGROK_ORIGIN = re.compile(r"https://[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.ngrok-free\.(?:app|dev)")
NGROK_AGENT_CONFIG = """version: 3
agent:
  web_addr: false
  remote_management: false
  update_check: false
  log: stdout
  log_format: json
  log_level: info
"""


def local(service):
    return f"http://127.0.0.1:{PORTS[service]}"


def sha256(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def deadline(seconds, test, message):
    until = time.monotonic() + seconds
    while time.monotonic() < until:
        result = test()
        if result:
            return result
        time.sleep(1)
    raise RuntimeError(message)


def body(url, data=None, headers=None, form=False):
    fields = dict(headers or {})
    encoded = None
    if data is not None:
        encoded = (urlencode(data) if form else json.dumps(data)).encode()
        fields["Content-Type"] = "application/x-www-form-urlencoded" if form else "application/json"
    with urlopen(Request(url, data=encoded, headers=fields), timeout=6) as result:
        raw = result.read()
        if raw:
            return json.loads(raw)
        return result.headers.get("Location", "")


def ready(url, headers=None):
    try:
        return body(url, headers=headers)
    except (URLError, TimeoutError, ValueError):
        return False


def ngrok_started(log, expected):
    for line in log.splitlines():
        try:
            event = json.loads(line)
        except ValueError:
            continue
        if not isinstance(event, dict) or event.get("msg") != "started tunnel":
            continue
        if event.get("url") != expected:
            raise RuntimeError("ngrok started an endpoint with an unexpected hostname.")
        return expected
    return None


def write_redacted_log(stream, path, secret):
    with stream, path.open("wb") as output:
        for line in stream:
            output.write(line.replace(secret, b"[redacted]"))
            output.flush()


class Demo:
    def __init__(self, args):
        self.args = args
        self.folder = Path(os.environ["LOCALAPPDATA"]) / "WarehouseOS" / ("demo-" + (args.run_id or secrets.token_hex(6)))
        self.children = {}
        self.commands = {}
        self.env = {key: value for key, value in os.environ.items() if not key.upper().startswith(PRIVATE_PREFIXES)}
        self.env["JAVA_HOME"] = str(args.java.parent.parent)
        self.env["JAVA"] = str(args.java)
        self.env["JAVA_TOOL_OPTIONS"] = "-XX:ActiveProcessorCount=2"
        self.pg = args.postgres_bin
        self.database = "warehouse_os_test"
        self.admin_password, self.owner_password, self.runtime_password, self.diagnostic_password = (
            secrets.token_hex(24) for _ in range(4)
        )
        self.identity_password = secrets.token_hex(24)
        self.engine_token = secrets.token_hex(32)
        self.postgres_running = False
        self.ngrok_authtoken = os.environ.pop("NGROK_AUTHTOKEN", "") if args.ngrok else ""
        self.ngrok_launches = 0
        if args.ngrok and not re.fullmatch(r"[A-Za-z0-9_-]{20,512}", self.ngrok_authtoken):
            raise ValueError("Provide the user's protected ngrok agent authtoken.")
        self.reviewer_name = "demo-reviewer"
        self.reviewer_password = secrets.token_urlsafe(30)
        if args.public_reviewer:
            username = os.environ.pop("WAREHOUSE_DEMO_PUBLIC_USERNAME", "")
            password = os.environ.pop("WAREHOUSE_DEMO_PUBLIC_PASSWORD", "")
            if (not re.fullmatch(r"[A-Za-z0-9_][A-Za-z0-9_.-]{2,47}", username)
                    or username.lower() in {"admin", "demo-operator", "demo-bootstrap"}
                    or not 6 <= len(password) <= 120):
                raise ValueError("Provide a distinct disposable reviewer username and password.")
            self.reviewer_name, self.reviewer_password = username, password
        self.public_directory = self.folder / "public"
        self.restored = None
        if args.restore_run:
            previous = self.folder.parent / f"demo-{args.restore_run}"
            manifest = json.loads((previous / "public.json").read_text(encoding="utf-8"))
            archive = previous / f"{self.database}.dump"
            if (manifest.get("url") != args.ngrok_origin or manifest.get("provider") != "ngrok"
                    or not re.fullmatch(r"DEMO_[A-F0-9]{8}", manifest.get("tenantCode", ""))
                    or manifest.get("reviewer") != self.reviewer_name or sha256(archive) != args.restore_sha256):
                raise ValueError("The protected demo checkpoint does not match this origin, reviewer or archive.")
            self.restored = (archive, manifest["tenantCode"])

    def start(self, name, command, environment=None, cwd=None, redact=None, log_name=None):
        arguments = [str(arg) for arg in command]
        kwargs = dict(cwd=cwd, env=environment or self.env, stderr=subprocess.STDOUT,
                      stdin=subprocess.DEVNULL, creationflags=subprocess.CREATE_NO_WINDOW)
        log = self.folder / (log_name or name + ".log")
        if redact:
            child = subprocess.Popen(arguments, stdout=subprocess.PIPE, **kwargs)
            Thread(target=write_redacted_log, args=(child.stdout, log, redact.encode("ascii"))).start()
        else:
            self.commands[name] = (command, environment, cwd)
            with log.open("wb") as output:
                child = subprocess.Popen(arguments, stdout=output, **kwargs)
        self.children[name] = child
        return child

    def run(self, name, command, environment=None, cwd=None, input_text=None):
        with (self.folder / (name + ".log")).open("wb") as output:
            result = subprocess.run([str(arg) for arg in command], cwd=cwd, env=environment or self.env,
                                    stdout=output, stderr=subprocess.STDOUT, input=input_text,
                                    encoding="utf-8", creationflags=subprocess.CREATE_NO_WINDOW)
        if result.returncode != 0:
            raise RuntimeError(f"{name} failed with exit {result.returncode}. See {name}.log.")

    def initialize(self):
        for port in (*PORTS.values(), 18885, 2016):
            with socket.socket() as listener:
                listener.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)
                try:
                    listener.bind(("127.0.0.1", port))
                except OSError:
                    raise RuntimeError(f"Demo port {port} is already in use or unavailable.") from None
        checksums = {name: digest for digest, name in
                     (line.split() for line in (HERE / "windows-tools.sha256").read_text(encoding="ascii").splitlines())}
        if self.args.ngrok:
            checksums["ngrok"] = self.args.ngrok_sha256.lower()
        tools = ["keycloak", "caddy"]
        if not self.args.local_training:
            tools.append("ngrok" if self.args.ngrok else "cloudflared")
        for name in tools:
            path = getattr(self.args, name)
            if sha256(path) != checksums[name]:
                raise RuntimeError(f"Release tool SHA256 mismatch for {path.name}.")
        self.folder.mkdir(parents=True)
        identity = subprocess.check_output(["whoami", "/user", "/fo", "csv", "/nh"], encoding="utf-8")
        sid = next(csv.reader(identity.splitlines()))[1]
        subprocess.run(["icacls", self.folder, "/inheritance:r", "/grant:r", f"*{sid}:(OI)(CI)F"],
                       check=True, stdout=subprocess.DEVNULL)
        self.public_directory.mkdir()
        print(f"Demo evidence directory {self.folder}", flush=True)

    def start_database(self):
        password_file = self.folder / "initdb-password.tmp"
        password_file.write_text(self.admin_password + "\n", encoding="ascii")
        try:
            self.run("initdb", [self.pg / "initdb.exe", "-D", self.folder / "postgres", "-U", "warehouse_local_admin",
                                "--encoding=UTF8", "--auth=scram-sha-256", "--pwfile", password_file])
        finally:
            password_file.unlink(missing_ok=True)
        self.open_database()
        provision = (HERE / "postgres" / "01-provision.sh").read_text(encoding="utf-8").split("<<'SQL'\n", 1)[1]
        provision = provision.rsplit("\nSQL", 1)[0].replace("warehouse_os", self.database)
        with_bootstrap = dict(self.env, PGPASSWORD=self.admin_password,
                              WAREHOUSE_MIGRATION_PASSWORD=self.owner_password,
                              WAREHOUSE_DB_PASSWORD=self.runtime_password,
                              WAREHOUSE_DIAGNOSTICS_PASSWORD=self.diagnostic_password,
                              WAREHOUSE_IDENTITY_DB_PASSWORD=self.identity_password)
        self.run("pg-provision", self.psql("postgres", "warehouse_local_admin"), with_bootstrap, input_text=provision)
        self.database_url = f"jdbc:postgresql://127.0.0.1:{PORTS['postgres']}/{self.database}"
        if self.restored:
            archive, _ = self.restored
            self.run("restore-verified-demo", [self.pg / "pg_restore.exe", "-h", "127.0.0.1",
                     "-p", PORTS["postgres"], "-U", "warehouse_local_admin", "-w", "--exit-on-error",
                     "--single-transaction", "-d", self.database, archive],
                     dict(self.env, PGPASSWORD=self.admin_password))
            print("Restored the verified synthetic application checkpoint into the isolated cluster.", flush=True)
        self.run("flyway", [self.args.java, "-Xmx300m", "-jar", self.args.jar, "migrate-release-database"],
                 dict(self.env, WAREHOUSE_RELEASE_DB_URL=self.database_url, WAREHOUSE_RELEASE_DB_USER="warehouse_app",
                      WAREHOUSE_RELEASE_DB_PASSWORD=self.owner_password,
                      WAREHOUSE_RELEASE_SCHEMA_VERSION=self.args.schema_version))

    def open_database(self):
        parameters = f"-h 127.0.0.1 -p {PORTS['postgres']} -c shared_buffers=48MB -c max_connections=18"
        self.run("pg-start", [self.pg / "pg_ctl.exe", "-D", self.folder / "postgres", "-o", parameters,
                              "-l", self.folder / "postgres.log", "-w", "start"])
        self.postgres_running = True

    def psql(self, database, role):
        return [self.pg / "psql.exe", "-X", "-w", "-h", "127.0.0.1", "-p", PORTS["postgres"],
                "-U", role, "-d", database, "-v", "ON_ERROR_STOP=1"]

    def start_cloudflare(self):
        config = self.folder / "cloudflared.yml"
        config.write_text("{}\n", encoding="utf-8")
        tunnel = self.start("tunnel", [self.args.cloudflared, "tunnel", "--config", config, "--no-autoupdate",
                                       "--protocol", "http2", "--url", local("edge"),
                                       "--http-host-header", f"127.0.0.1:{PORTS['edge']}"])

        def public_origin():
            self.check_stop()
            if tunnel.poll() is not None:
                raise RuntimeError("Cloudflare exited before registering. Review tunnel.log.")
            notice = (self.folder / "tunnel.log").read_text(encoding="utf-8", errors="replace")
            origin = re.search(r"https://[a-z0-9-]+\.trycloudflare\.com", notice)
            if origin and "Registered tunnel connection" in notice:
                return origin.group(0)
            return None

        return deadline(75, public_origin, "Cloudflare did not register within 75 seconds.")

    def tunnel_notice(self, message):
        print(f"{datetime.now().astimezone().isoformat(timespec='seconds')} ngrok: {message}", flush=True)

    def start_ngrok(self, attempts=3):
        for attempt in range(1, attempts + 1):
            self.check_stop()
            try:
                return self.register_ngrok()
            except TimeoutError as failure:
                self.tunnel_notice(f"Registration attempt {attempt}/{attempts} failed: {failure}")
                self.stop_child("tunnel")
                if attempt == attempts:
                    raise RuntimeError("ngrok registration retries exhausted. Review the protected tunnel logs.") from None
                for _ in range(attempt * 8):
                    self.check_stop()
                    time.sleep(1)
            except RuntimeError:
                self.stop_child("tunnel")
                raise

    def register_ngrok(self):
        config = self.folder / "ngrok.yml"
        config.write_text(NGROK_AGENT_CONFIG, encoding="utf-8")
        token = self.ngrok_authtoken
        self.ngrok_launches += 1
        log_name = "tunnel.log" if self.ngrok_launches == 1 else f"tunnel-{self.ngrok_launches}.log"
        self.tunnel_notice(f"Starting agent. Protected log: {log_name}.")
        tunnel = self.start("tunnel", [self.args.ngrok, "http", local("edge"), "--config", config,
                                       "--url", self.args.ngrok_origin, "--inspect=false"],
                            dict(self.env, NGROK_AUTHTOKEN=token), redact=token, log_name=log_name)
        log = self.folder / log_name

        def public_origin():
            self.check_stop()
            if tunnel.poll() is not None:
                raise TimeoutError(f"Agent exited before registering. See {log_name}.")
            if log.is_file():
                return ngrok_started(log.read_text(encoding="utf-8", errors="replace"), self.args.ngrok_origin)
            return None

        until = time.monotonic() + 75
        while time.monotonic() < until:
            origin = public_origin()
            if origin:
                self.tunnel_notice("Registered the configured HTTPS hostname.")
                return origin
            time.sleep(1)
        raise TimeoutError(f"No registration in 75 seconds. See {log_name}.")

    def public_tunnel_ready(self):
        result = subprocess.run(
            ["curl.exe", "--ipv4", "--fail", "--silent", "--max-time", "8",
             "--header", "ngrok-skip-browser-warning: 1", self.origin + "/actuator/health"],
            capture_output=True, env=self.env, creationflags=subprocess.CREATE_NO_WINDOW,
        )
        if result.returncode != 0:
            return False
        try:
            return json.loads(result.stdout).get("status") == "UP"
        except (AttributeError, ValueError):
            return False

    def monitor(self):
        failures = repairs = 0
        next_probe = time.monotonic() + 300
        repair_after = 0
        while not (self.folder / "stop").exists():
            for name, child in self.children.items():
                if child.poll() is not None and (name != "tunnel" or not self.args.ngrok):
                    raise RuntimeError(f"The {name} process exited. The tunnel is shutting down.")
            if self.args.ngrok and time.monotonic() >= next_probe:
                tunnel = self.children["tunnel"]
                if tunnel.poll() is None and self.public_tunnel_ready():
                    if failures:
                        self.tunnel_notice("Public health recovered.")
                    failures = repairs = 0
                    next_probe = time.monotonic() + 300
                else:
                    next_probe = time.monotonic() + 45
                    failures += 1
                    if failures == 1:
                        self.tunnel_notice("Public health is unavailable. Waiting for agent reconnection.")
                    if failures >= 3 and repairs < 3 and time.monotonic() >= repair_after:
                        repairs += 1
                        self.tunnel_notice(f"Replacing the owned agent only (recovery {repairs}/3).")
                        self.stop_child("tunnel")
                        try:
                            self.start_ngrok(attempts=1)
                        except RuntimeError as failure:
                            self.tunnel_notice(str(failure))
                        repair_after = time.monotonic() + 180
                        if repairs == 3:
                            self.tunnel_notice("Recovery limit reached. Health probes continue. Use the status and restart scripts if needed.")
            time.sleep(3)

    def start_identity(self):
        if self.args.local_training:
            self.origin = local("edge")
        else:
            self.origin = self.start_ngrok() if self.args.ngrok else self.start_cloudflare()
        self.hostname = urlsplit(self.origin).netloc
        self.issuer = self.origin + "/realms/warehouseos"
        with ZipFile(self.args.keycloak) as archive:
            archive.extractall(self.folder)
        keycloak = self.folder / "keycloak-26.8.2"
        theme = keycloak / "themes" / "warehouseos"
        shutil.copytree(REPO / "infrastructure/keycloak/themes/warehouseos", theme)
        fonts = theme / "login/resources/fonts"
        fonts.mkdir(parents=True, exist_ok=True)
        for name in ("inter.woff2", "Inter-OFL.txt"):
            shutil.copyfile(REPO / "frontend/public/fonts" / name, fonts / name)
        imports = keycloak / "data" / "import"
        imports.mkdir(parents=True, exist_ok=True)
        realm_command = [sys.executable, HERE / "render-realm.py", self.hostname, imports / "realm.json"]
        if self.args.local_training:
            realm_command.append("--loopback-training")
        self.run("render-realm", realm_command)
        admin = secrets.token_hex(24)
        self.start("identity", [keycloak / "bin" / "kc.bat", "start", "--import-realm"],
                   dict(self.env, KC_HTTP_HOST="127.0.0.1", KC_HTTP_PORT=str(PORTS["identity"]),
                        KC_HTTP_ENABLED="true", KC_HTTP_MANAGEMENT_HOST="127.0.0.1", KC_HTTP_MANAGEMENT_PORT="18885",
                        KC_HOSTNAME=self.origin, KC_HOSTNAME_STRICT="true", KC_PROXY_HEADERS="xforwarded",
                        KC_BOOTSTRAP_ADMIN_USERNAME="demo-bootstrap", KC_BOOTSTRAP_ADMIN_PASSWORD=admin,
                        KC_DB="postgres", KC_DB_USERNAME="warehouse_identity", KC_DB_PASSWORD=self.identity_password,
                        KC_DB_URL=f"jdbc:postgresql://127.0.0.1:{PORTS['postgres']}/warehouse_identity",
                        JAVA_OPTS_KC_HEAP="-Xms96m -Xmx420m"), cwd=keycloak)
        scheme = "http" if self.args.local_training else "https"
        port = str(PORTS["edge"]) if self.args.local_training else "443"
        self.forward = {"X-Forwarded-Proto": scheme, "X-Forwarded-Host": self.hostname, "X-Forwarded-Port": port}
        self.wait_identity()
        auth = body(local("identity") + "/realms/master/protocol/openid-connect/token", {
            "grant_type": "password", "client_id": "admin-cli", "username": "demo-bootstrap", "password": admin,
        }, self.forward, form=True)
        headers = {**self.forward, "Authorization": "Bearer " + auth["access_token"]}
        actors = {}
        operator_password = secrets.token_urlsafe(30)
        while secrets.compare_digest(operator_password.encode(), self.reviewer_password.encode()):
            operator_password = secrets.token_urlsafe(30)
        for username, password in (("demo-operator", operator_password), (self.reviewer_name, self.reviewer_password)):
            location = body(local("identity") + "/admin/realms/warehouseos/users", {
                "username": username, "enabled": True, "firstName": "Warehouse",
                "lastName": "Operator" if username == "demo-operator" else "Reviewer",
                "email": username + "@example.invalid", "emailVerified": True,
                "credentials": [{"type": "password", "value": password, "temporary": False}],
            }, headers)
            actors[username] = (location.rsplit("/", 1)[-1], password)
        self.actors = actors
        self.protect_reviewer(actors[self.reviewer_name][1])
        operator = actors["demo-operator"][0]
        self.run("bind-operator", self.psql(self.database, "warehouse_app") +
                 ["-v", f"issuer={self.issuer}", "-v", f"subject={operator}"],
                 dict(self.env, PGPASSWORD=self.owner_password), input_text="""
BEGIN;
INSERT INTO iam.user_profile(issuer,subject,display_name) VALUES (:'issuer',:'subject','Synthetic demo operator');
INSERT INTO iam.user_role(user_id,role_id,scope)
 SELECT p.id,r.id,'GLOBAL' FROM iam.user_profile p CROSS JOIN iam.role_master r
 WHERE p.issuer=:'issuer' AND p.subject=:'subject' AND r.code='PLATFORM_ADMIN';
COMMIT;
""")

    def wait_identity(self):
        discovery = local("identity") + "/realms/warehouseos/.well-known/openid-configuration"

        def identity_ready():
            if self.children["identity"].poll() is not None:
                raise RuntimeError("Isolated Keycloak exited early. See identity.log.")
            return ready(discovery, headers=self.forward)

        deadline(160, identity_ready, "Isolated identity realm did not become ready.")

    def protect_reviewer(self, password):
        environment = {key: value for key, value in self.env.items() if key.upper() != "PSMODULEPATH"}
        self.run("secure-reviewer-secret", ["powershell.exe", "-NoProfile", "-NonInteractive", "-Command",
                 "$ErrorActionPreference='Stop'; $secret=[Console]::In.ReadToEnd(); "
                 "ConvertFrom-SecureString (ConvertTo-SecureString $secret -AsPlainText -Force)"],
                 environment, input_text=password)
        generated = self.folder / "secure-reviewer-secret.log"
        if not re.fullmatch(r"[0-9a-f]{100,}", generated.read_text(encoding="ascii").strip()):
            raise RuntimeError("The Windows reviewer credential was not encrypted as expected.")
        generated.replace(self.folder / "reviewer-password.dpapi")

    def start_application(self):
        receiver_file = self.folder / "receiver.json"
        self.start("receiver", ["node.exe", REPO / "frontend/e2e/fixtures/operations-receiver.mjs", receiver_file])
        deadline(20, receiver_file.exists, "The loopback delivery receiver did not become ready.")
        receiver_port = json.loads(receiver_file.read_text(encoding="utf-8"))["port"]
        self.start("ai", [self.args.python, "-m", "uvicorn", "warehouse_copilot.service:app_factory", "--factory",
                          "--host", "127.0.0.1", "--port", PORTS["ai"], "--no-access-log"],
                   dict(self.env, WAREHOUSE_COPILOT_INTERNAL_TOKEN=self.engine_token,
                        WAREHOUSE_COPILOT_GEMINI_ENABLED="false", OPENBLAS_NUM_THREADS="1"), cwd=REPO / "ai-engine")
        self.wait_ai()
        self.backend_environment = dict(
            self.env, WAREHOUSE_DB_URL=self.database_url, WAREHOUSE_DB_USER="warehouse_runtime",
            WAREHOUSE_DB_PASSWORD=self.runtime_password, WAREHOUSE_DIAGNOSTICS_PASSWORD=self.diagnostic_password,
            WAREHOUSE_OIDC_ISSUER=self.issuer, WAREHOUSE_OIDC_AUDIENCE="warehouseos-api",
            WAREHOUSE_OIDC_JWKS_URI=local("identity") + "/realms/warehouseos/protocol/openid-connect/certs",
            WAREHOUSE_COPILOT_ENGINE_PORT=str(PORTS["ai"]), WAREHOUSE_COPILOT_INTERNAL_TOKEN=self.engine_token,
            WAREHOUSE_OPERATIONS_WORKER_ENABLED="true", WAREHOUSE_OPERATIONS_HOST_CODE="LOCAL",
            WAREHOUSE_ENDPOINT_EDGE_RECEIVER=f"http://127.0.0.1:{receiver_port}/warehouse-events")
        self.start_backend()
        edge_site = f"http://{self.hostname}:{PORTS['edge']}" if self.args.ngrok else local("edge")
        self.start("edge", [self.args.caddy, "run", "--adapter", "caddyfile", "--config", REPO / "frontend/Caddyfile"],
                   dict(self.env, WAREHOUSE_PUBLIC_HOST=self.hostname, WAREHOUSE_EDGE_SITE=edge_site,
                        WAREHOUSE_EDGE_BIND="127.0.0.1", WAREHOUSE_EDGE_BACKEND=urlsplit(local("backend")).netloc,
                        WAREHOUSE_EDGE_FORWARD_SCHEME=self.forward["X-Forwarded-Proto"],
                        WAREHOUSE_EDGE_FORWARD_PORT=self.forward["X-Forwarded-Port"],
                        WAREHOUSE_EDGE_IDENTITY=urlsplit(local("identity")).netloc,
                        WAREHOUSE_EDGE_ROOT=self.args.dist.as_posix(), XDG_CONFIG_HOME=str(self.folder / "edge-config"),
                        XDG_DATA_HOME=str(self.folder / "edge-data"),
                        WAREHOUSE_DEMO_PUBLIC_DIR=self.public_directory.as_posix()),
                   cwd=self.folder)
        if self.args.local_training:
            deadline(35, lambda: ready(local("edge") + "/actuator/health"), "Training edge did not become ready.")
        else:
            self.wait_public("public-smoke")

    def wait_ai(self):
        deadline(90, lambda: ready(local("ai") + "/internal/health",
                                  {"Authorization": "Bearer " + self.engine_token}), "Demo AI did not become ready.")

    def wait_public(self, name):
        smoke = [sys.executable, HERE / "check-public.py", self.origin]
        if self.args.ngrok:
            smoke.append("--ipv4")

        def verify():
            self.check_stop()
            with (self.folder / (name + ".log")).open("wb") as output:
                try:
                    result = subprocess.run(smoke, stdout=output, stderr=subprocess.STDOUT, timeout=45,
                                            creationflags=subprocess.CREATE_NO_WINDOW, env=self.env)
                except subprocess.TimeoutExpired:
                    output.write(b"Public HTTPS readiness checks exceeded 45 seconds.\n")
                    return False
            return result.returncode == 0

        deadline(100, verify, f"The public HTTPS edge failed readiness or route isolation. Review {name}.log.")

    def ngrok_ipv4(self):
        def find_address():
            self.check_stop()
            result = subprocess.run(["curl.exe", "--ipv4", "--fail", "--silent", "--show-error", "--max-time", "10",
                                     "--output", "NUL", "--write-out", "%{remote_ip}", self.origin + "/actuator/health"],
                                    capture_output=True, encoding="ascii", env=self.env,
                                    creationflags=subprocess.CREATE_NO_WINDOW)
            if result.returncode != 0:
                return None
            address = IPv4Address(result.stdout.strip())
            if not address.is_global:
                raise RuntimeError("ngrok did not report a public IPv4 address.")
            return str(address)

        return deadline(35, find_address, "ngrok did not answer the IPv4 readiness probe.")

    def start_backend(self):
        self.start("backend", [self.args.java, "-Xms96m", "-Xmx384m", "-jar", self.args.jar,
                               "--spring.profiles.active=production", "--server.address=127.0.0.1",
                               f"--server.port={PORTS['backend']}"], self.backend_environment)
        deadline(130, lambda: ready(local("backend") + "/actuator/health"), "Demo backend did not become ready.")

    def seed(self):
        code = self.restored[1] if self.restored else "DEMO_" + secrets.token_hex(4).upper()
        browser = dict(self.env, WAREHOUSE_E2E_URL=self.origin, WAREHOUSE_E2E_BROWSER="msedge",
                       WAREHOUSE_E2E_USERNAME="demo-operator", WAREHOUSE_E2E_PASSWORD=self.actors["demo-operator"][1],
                       WAREHOUSE_DEMO_TENANT_CODE=code)
        if self.args.capture_training:
            training = self.folder / "training-screenshots"
            training.mkdir()
            browser["WAREHOUSE_E2E_TRAINING_SCREENSHOTS"] = str(training)
        if self.args.ngrok:
            # Playwright's Node API client can select an IPv6 path that resets on the Windows host.
            browser["NODE_OPTIONS"] = "--dns-result-order=ipv4first --no-network-family-autoselection"
            # Use the IPv4 edge that answered the HTTPS readiness probe in the isolated Edge tests.
            browser["WAREHOUSE_E2E_NGROK_IPV4"] = self.ngrok_ipv4()
        for feature in ("OPERATIONS", "COPILOT", "WORKBENCH", "SUPPORT", "RECOVERY", "PREDICTION", "AUTOMATION"):
            browser["WAREHOUSE_E2E_" + feature] = "true"
        if not self.restored:
            self.run("seed-browser", ["node.exe", "node_modules/@playwright/test/cli.js", "test", "--grep",
                                      "receives, allocates, picks"], browser, REPO / "frontend")
        if self.args.local_training:
            self.run("training-schema", self.psql(self.database, "warehouse_app") + ["-At", "-f", HERE / "training-schema.sql"],
                     dict(self.env, PGPASSWORD=self.owner_password))
            return
        self.check_stop()
        reviewer_subject, reviewer_password = self.actors[self.reviewer_name]
        reviewer_env = dict(browser, WAREHOUSE_E2E_VIEWER_SUBJECT=reviewer_subject,
                            WAREHOUSE_E2E_VIEWER_USERNAME=self.reviewer_name, WAREHOUSE_E2E_VIEWER_PASSWORD=reviewer_password)
        reviewer_test = ["node.exe", "e2e/fixtures/verify-public-reviewer.mjs"]
        reviewer_setup = [*reviewer_test, "--restore-reviewer"] if self.restored else reviewer_test
        self.run("reviewer-browser", reviewer_setup, dict(reviewer_env, WAREHOUSE_DEMO_SCREENSHOTS=str(self.folder)),
                 REPO / "frontend")
        self.check_stop()
        if not self.restored:
            self.backup_and_restart()
            self.check_stop()
            if self.args.ngrok:
                reviewer_env["WAREHOUSE_E2E_NGROK_IPV4"] = self.ngrok_ipv4()
            self.run("reviewer-after-restart", [*reviewer_test, "--verify-existing"], reviewer_env, REPO / "frontend")
        self.check_stop()
        if self.args.public_reviewer:
            access = {"username": self.reviewer_name, "password": reviewer_password}
            temporary = self.folder / "demo-access.tmp"
            temporary.write_text(json.dumps(access), encoding="utf-8")
            temporary.replace(self.public_directory / "demo-access.json")
            if self.args.ngrok:
                def access_matches():
                    self.check_stop()
                    result = subprocess.run(
                        ["curl.exe", "--ipv4", "--fail", "--silent", "--max-time", "8",
                         self.origin + "/demo-access.json"], capture_output=True, env=self.env,
                        creationflags=subprocess.CREATE_NO_WINDOW,
                    )
                    if result.returncode != 0:
                        return False
                    try:
                        return json.loads(result.stdout) == access
                    except (json.JSONDecodeError, UnicodeError):
                        return False

                deadline(25, access_matches, "The isolated public reviewer manifest did not validate.")
            elif body(self.origin + "/demo-access.json") != access:
                raise RuntimeError("The isolated public reviewer manifest did not validate.")
            self.run("public-landing-browser", [*reviewer_test, "--verify-landing"], reviewer_env, REPO / "frontend")
        metadata = self.folder / "public.tmp"
        metadata.write_text(json.dumps({
            "url": self.origin, "reviewer": self.reviewer_name, "tenantCode": code,
            "provider": "ngrok" if self.args.ngrok else "cloudflare",
        }), encoding="utf-8")
        metadata.replace(self.folder / "public.json")
        if self.args.ngrok and self.args.run_id and not self.restored:
            control = self.folder.parent / "public-controller"
            if control.is_dir():
                checkpoint = control / f"checkpoint-{self.args.run_id}.tmp"
                checkpoint.write_text(json.dumps({"runId": self.args.run_id, "origin": self.origin,
                                                  "sha256": sha256(self.folder / f"{self.database}.dump")}),
                                      encoding="utf-8")
                checkpoint.replace(control / "verified-demo.json")
        print(f"Verified public demo {self.origin} with synthetic tenant {code}.", flush=True)
        print("Use the Windows-protected reviewer credential file. Keep it out of Git and chat.", flush=True)

    def backup_and_restart(self):
        admin = dict(self.env, PGPASSWORD=self.admin_password)

        def query(database, sql):
            return subprocess.check_output([str(arg) for arg in self.psql(database, "warehouse_local_admin")] +
                                           ["-At", "-c", sql], env=admin, encoding="utf-8",
                                           creationflags=subprocess.CREATE_NO_WINDOW).strip()

        snapshots = [
            (self.database, "warehouse_demo_restore", """
                SELECT count(*)||':'||(SELECT max(installed_rank) FROM warehouseos_meta.flyway_schema_history)
                FROM tenant.tenant_master"""),
            ("warehouse_identity", "warehouse_identity_restore", """
                SELECT count(*) FROM user_entity u JOIN realm r ON r.id=u.realm_id WHERE r.name='warehouseos'"""),
        ]
        for database, restore, evidence in snapshots:
            flags = ["-h", "127.0.0.1", "-p", PORTS["postgres"], "-U", "warehouse_local_admin", "-w"]
            archive = self.folder / (database + ".dump")
            self.run("backup-" + database, [self.pg / "pg_dump.exe", *flags, "-Fc", "-f", archive, database], admin)
            query("postgres", "CREATE DATABASE " + restore)
            try:
                self.run("restore-" + database, [self.pg / "pg_restore.exe", *flags, "--exit-on-error",
                         "--single-transaction", "-d", restore, archive], admin)
                if query(database, evidence) != query(restore, evidence):
                    raise RuntimeError("Restored evidence differs from " + database)
            finally:
                query("postgres", "DROP DATABASE " + restore)
            print(f"Restored and reconciled {database} archive ({archive.stat().st_size} bytes).", flush=True)
        self.stop_child("edge")
        deadline(35, lambda: query(self.database, """
            SELECT count(*) FROM scheduler.job_execution
            WHERE status IN ('QUEUED','RUNNING','CANCEL_REQUESTED')
            """) == "0", "The demo scheduler did not drain before the restart.")
        for name in ("backend", "identity", "ai"):
            self.stop_child(name)
        self.stop_database()
        self.open_database()
        for name in ("identity", "ai", "backend", "edge"):
            command, environment, cwd = self.commands[name]
            if name == "identity":
                environment = {key: value for key, value in environment.items() if not key.startswith("KC_BOOTSTRAP_")}
            self.start(name, command, environment, cwd)
            if name == "identity":
                self.wait_identity()
            if name == "ai":
                self.wait_ai()
        self.wait_public("public-smoke-after-restart")
        print("Public HTTPS smoke passed after restarting the isolated application services and PostgreSQL.", flush=True)

    def stop_child(self, name):
        child = self.children.get(name)
        if child and child.poll() is None:
            subprocess.run(["taskkill", "/PID", str(child.pid), "/T", "/F"], stdout=subprocess.DEVNULL,
                           stderr=subprocess.DEVNULL, creationflags=subprocess.CREATE_NO_WINDOW)
            child.wait(timeout=10)

    def check_stop(self):
        if (self.folder / "stop").exists():
            raise KeyboardInterrupt

    def close(self):
        for name in ("tunnel", "edge", "backend", "identity", "receiver", "ai"):
            self.stop_child(name)
        (self.public_directory / "demo-access.json").unlink(missing_ok=True)
        self.stop_database()

    def stop_database(self):
        if self.postgres_running:
            self.run("pg-stop", [self.pg / "pg_ctl.exe", "-D", self.folder / "postgres", "-m", "fast", "-w", "stop"])
            self.postgres_running = False


def main():
    if os.name != "nt":
        raise SystemExit("This launcher requires Windows.")
    parser = argparse.ArgumentParser(description=__doc__)
    def existing_path(path):
        return Path(path).resolve(strict=True)

    for name in ("java", "python", "postgres-bin", "keycloak", "caddy", "jar", "dist"):
        parser.add_argument("--" + name, required=True, type=existing_path)
    tunnel = parser.add_mutually_exclusive_group(required=True)
    tunnel.add_argument("--cloudflared", type=existing_path)
    tunnel.add_argument("--ngrok", type=existing_path)
    tunnel.add_argument("--local-training", action="store_true", help="Run an isolated loopback screenshot workflow and exit.")
    parser.add_argument("--ngrok-origin")
    parser.add_argument("--ngrok-sha256")
    parser.add_argument("--schema-version", required=True)
    parser.add_argument("--run-id", help="Run identifier assigned by the Windows public demo controller.")
    parser.add_argument("--public-reviewer", action="store_true",
                        help="Publish the provided disposable reviewer on the isolated demo landing page.")
    parser.add_argument("--capture-training", action="store_true",
                        help="Capture screenshots of the isolated synthetic training data.")
    parser.add_argument("--restore-run", help="Restore the application archive from a verified isolated run.")
    parser.add_argument("--restore-sha256", help="Verified SHA256 of the isolated application archive.")
    args = parser.parse_args()
    if args.run_id and not re.fullmatch(r"[0-9a-f]{12}", args.run_id):
        parser.error("--run-id requires twelve lowercase hexadecimal characters")
    if args.local_training and (args.public_reviewer or args.ngrok_origin or args.ngrok_sha256 or args.restore_run or args.restore_sha256):
        parser.error("training uses a fresh private cluster with separate identities")
    if args.local_training:
        args.capture_training = True
    if args.ngrok and (not NGROK_ORIGIN.fullmatch(args.ngrok_origin or "")
                       or not re.fullmatch(r"[0-9a-fA-F]{64}", args.ngrok_sha256 or "")):
        parser.error("--ngrok requires the account-assigned free HTTPS origin and verified executable SHA256")
    if args.cloudflared and (args.ngrok_origin or args.ngrok_sha256):
        parser.error("ngrok configuration applies only to the ngrok agent")
    if args.restore_run or args.restore_sha256:
        if (not args.ngrok or not re.fullmatch(r"[0-9a-f]{12}", args.restore_run or "")
                or not re.fullmatch(r"[a-f0-9]{64}", args.restore_sha256 or "")):
            parser.error("Checkpoint restore requires ngrok, a verified run ID and its lowercase SHA256")
    demo = Demo(args)
    try:
        demo.initialize()
        demo.check_stop()
        demo.start_database()
        demo.check_stop()
        demo.start_identity()
        demo.check_stop()
        demo.start_application()
        demo.check_stop()
        demo.seed()
        if not args.local_training:
            demo.monitor()
    except KeyboardInterrupt:
        pass
    except HTTPError as failure:
        raise SystemExit(f"HTTP {failure.code} during demo provisioning. Check the protected logs.") from None
    finally:
        demo.close()


if __name__ == "__main__":
    main()
