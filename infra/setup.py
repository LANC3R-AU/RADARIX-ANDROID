"""One-time bootstrap. Never replace existing credentials."""

import argparse, json, os, re, secrets, subprocess
from pathlib import Path

parser = argparse.ArgumentParser()
parser.add_argument("--domain", default="localhost")
args = parser.parse_args()
domain = args.domain
if not re.fullmatch("[a-z0-9][a-z0-9.-]+", domain):
    parser.error("Invalid domain")
root = Path(__file__).resolve().parent
os.umask(0o077)
folder = root / "secrets"
folder.mkdir(mode=0o700, exist_ok=False)


def write(name, data):
    path = folder / name
    path.write_text(data)
    path.chmod(0o444)


def secret(name):
    value = secrets.token_hex(32)
    write(name, value)
    return value


secret("pg_admin")
secret("admin_password")
secret("grafana_password")
secret("identity_password")
db = secret("app_password")
cache = secret("cache_password")
key = secret("livekit_key")
signing = secret("livekit_secret")
write("database_url", f"postgresql+psycopg://radarix:{db}@database/radarix")
write("redis_url", f"redis://:{cache}@redis:6379/0")
write(
    "redis.conf",
    f'requirepass {cache}\nsave ""\nmaxmemory 96mb\nmaxmemory-policy noeviction\n',
)
dev = domain == "localhost"
host = "radio." + domain
issuer = "https://identity." + domain + "/realms/radarix"
write(
    "livekit.yaml",
    f"""port: 7880
rtc:
  tcp_port: 7881
  udp_port: 7882
  use_external_ip: {str(not dev).lower()}
  enable_loopback_candidate: {str(dev).lower()}
keys:
  {key}: {signing}
logging:
  level: warn
""",
)
write(
    "radarix-realm.json",
    json.dumps(
        {
            "realm": "radarix",
            "enabled": True,
            "sslRequired": "all",
            "accessTokenLifespan": 300,
            "registrationAllowed": False,
            "bruteForceProtected": True,
            "roles": {"realm": [{"name": "radarix-admin"}]},
            "clients": [
                {
                    "clientId": "radarix-web",
                    "publicClient": True,
                    "standardFlowEnabled": True,
                    "directAccessGrantsEnabled": False,
                    "redirectUris": [f"https://{host}/*"],
                    "webOrigins": [f"https://{host}"],
                    "attributes": {
                        "pkce.code.challenge.method": "S256",
                        "post.logout.redirect.uris": "+",
                    },
                    "protocolMappers": [
                        {
                            "name": "api-audience",
                            "protocol": "openid-connect",
                            "protocolMapper": "oidc-audience-mapper",
                            "config": {
                                "included.custom.audience": "radarix-api",
                                "access.token.claim": "true",
                            },
                        }
                    ],
                }
            ],
        }
    ),
)
if dev:
    subprocess.run(
        [
            "openssl",
            "req",
            "-x509",
            "-newkey",
            "rsa:3072",
            "-nodes",
            "-days",
            "30",
            "-subj",
            "/CN=RADARIX local test",
            "-addext",
            "subjectAltName=DNS:radio.localhost,DNS:identity.localhost,DNS:voice.localhost",
            "-keyout",
            str(folder / "tls.key"),
            "-out",
            str(folder / "tls.crt"),
        ],
        check=True,
    )
    (folder / "tls.crt").chmod(0o444)
(root / ".env").write_text(f"DOMAIN={domain}\nISSUER={issuer}\n")
