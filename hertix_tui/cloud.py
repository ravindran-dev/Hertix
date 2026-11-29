"""Supabase authentication and cloud song sync for Hertix TUI.

Reads public connection settings from environment variables or .env files
(SUPABASE_URL / VITE_SUPABASE_URL and SUPABASE_PUBLISHABLE_KEY /
VITE_SUPABASE_PUBLISHABLE_KEY). Never stores passwords; persists OAuth/JWT
tokens in ~/.local/share/hertix-tui/session.json (chmod 600).
"""
import base64
import getpass
import hashlib
import html
import http.server
import json
import os
import pathlib
import secrets
import subprocess
import sys
import termios
import threading
import time
import tty
import urllib.error
import urllib.parse
import urllib.request
import zlib

from hertix_tui.data import DATA_DIR, load_library, make_track, merge_tracks, save_library

HERTIX_DIR = pathlib.Path(__file__).resolve().parent.parent
SESSION_FILE = DATA_DIR / "session.json"
CLOUD_CACHE_DIR = DATA_DIR / "cloud"
OAUTH_PORT = 47821
OAUTH_REDIRECT = f"http://127.0.0.1:{OAUTH_PORT}/auth/callback"

# 24-bit ANSI half-block rendering of public/hertix-symbol.png (18x8 terminal cells)
_LOGO_B64 = (
    "eNqFV8m1HDEIvDsFXyYEIbS+DsUx/Bx8cAwO0JG4QEvTLfx8+cs0o4aiqkCfz+f7D25XvGKqF4WM"
    "3+Xrz+9f33+Er/Ukh6s2+eU9YHyjXWkckS58FDMh8KcNTPnK8qvPwJguLl4gxytFc2JAoHcidTwg"
    "CVw5fT67FKp0MXsJU7pQ5s6DGvvHR3yKYu6EA+vrnMqQsIUglouTGxguzjbhbzf0wKLLs/rOF7i1"
    "bnHrV/FxawpwppVvvTh6gZRnIROBivd6hVETnEyg0KPOHB+BkhApF0YgoCOB7jixSJ7KsxGIYgjf"
    "5X2i6aC0Tw7hGRvaiA3vQ4VGQUg7A/FqlGgOXYGZNc3deqAgJ6b0DhRE2BSOP7TwdlAQnckWSry6"
    "Tf08MJeoZroox8n/eQUaKiCnamKph6uESeXHoSEolffbC2nHU/9ff5AjSSfyAWUcjZuYg3gokI42"
    "hiKfx0n4NmgR3vl1uurQm/4HBKRR/D4MvUtIjvnFfEJ4eshlZwmm86zz8YD6JX/QW0TQeFMBb4JE"
    "SfhNEBhKV/gnPRAm/x9wUlT4Vv1Usgqej9IgeKVsNpJ8dH3zqGhG4iRD9EjVbblEhFtAenSwFP62"
    "9VO6OvHWGg/Zp3jIImkDdiANrp5CI1ah8aIRvpWz4HDwow7k8pJFvGr06pZOkjpmWqlkYfSRI8Sd"
    "0w0QQZ5cPaqDwY+qaXzjpHphPAzWWIU5zbM3NLdWHW1pOW1UKPs/Ct9pYgqRRh8Qod3CmTU0JBUx"
    "PC6OaXE3ItfWeFnCex6BuSmnnLmZFbu8koTKdVDEw7TiIzBS9EFfgWn1G5gKDHEHfm5a0hjnu+WA"
    "qIpGDhOGm1W6xSNe27KjCcKntRt3q9Mvj8JB1mzdOo1N42RbHDq9MQ9jRzgEHt4zKo4Jkx3LkH7E"
    "VQyklItFyOwIcSwJq2ypiB0GR+W5HRTIsVfPr9FxanQrtxX1YgoOf8UKdprC5+DSF+rppuPCvOaO"
    "HhrQLbIJnUVC3Vk22O5lYpx5evnTCsbCFmdgZ42Lb3h604y2SQNxWRQS35zcA5c0mpep4qcM9mPc"
    "R1TdXzts8f28XqUaSsLUxDDiQXKQQpfMxTSMdDgB9QNwmuXMQJyehBfnyJV+hYm2MEQgf0VhHOrA"
    "nlEyZAHrAaCg6owBQUCo+1ZNQ0LoRXzHg2ykrJw5IXlR/fvUMVvChBbiqMLZsz6hXZi4Anyx8GPz"
    "gFvLEthnQ/sYwwdFWtZtjSzl3H0QD3QbTTfbE1kr+txkwrPC9zaqSz+5u2NT7+B1bZClrHv+Bsn0"
    "cS1adqdb66EgdAs4xzX50HzZUo5dFO9VXd2TlDyJN7xPL197PkkS74ZUOczQdW+xrSkb9gqgQHuv"
    "Yc3yjiPtyeEP87zIZkkJVs7bwsauzitxmYHFw58G/vfQyv61TcaE3lSXmMvo2BmIqZPt/aJhEEU7"
    "qg1NEKGUOjxGnNQs9UIk9vKP0jVzjYtzvzv5g+FIZpqJEn2vxoalzFqW2cae7CxEdVxz2Lm2YfPi"
    "4NBOfDs2O6bTWF2bs+s97qeAMbmDP/fnmIY76JJ4FAY/SN1ejUnv0GdhOKE8uoLC/gKidWdz"
)


_LOGO_PNG = pathlib.Path(__file__).resolve().parent / "hertix-symbol.png"
_KITTY_LOGO_ID = 90


def _supports_kitty_graphics() -> bool:
    term = os.environ.get("TERM", "").lower()
    return (
        bool(os.environ.get("KITTY_WINDOW_ID"))
        or bool(os.environ.get("GHOSTTY_RESOURCES_DIR"))
        or "kitty" in term
        or "ghostty" in term
    )


def _print_kitty_logo(cols: int = 12, rows: int = 6) -> bool:
    if not _supports_kitty_graphics() or not _LOGO_PNG.is_file():
        return False
    try:
        b64 = base64.standard_b64encode(_LOGO_PNG.read_bytes())
        out = bytearray()
        offset = 0
        first = True
        while offset < len(b64):
            chunk = b64[offset:offset + 4096]
            more = 1 if offset + 4096 < len(b64) else 0
            if first:
                hdr = f"\x1b_Ga=T,f=100,i={_KITTY_LOGO_ID},c={cols},r={rows},C=1,q=2,m={more};".encode("ascii")
                first = False
            else:
                hdr = f"\x1b_Gm={more};".encode("ascii")
            out.extend(hdr)
            out.extend(chunk)
            out.extend(b"\x1b\\")
            offset += 4096
        out.extend(b"\n" * rows)
        sys.stdout.buffer.write(out)
        sys.stdout.buffer.flush()
        return True
    except Exception:
        return False


def _clear_kitty_logo() -> None:
    if not _supports_kitty_graphics():
        return
    try:
        sys.stdout.buffer.write(f"\x1b_Ga=d,d=i,i={_KITTY_LOGO_ID},q=2\x1b\\".encode("ascii"))
        sys.stdout.buffer.flush()
    except Exception:
        pass


def _render_logo() -> str:
    return zlib.decompress(base64.b64decode(_LOGO_B64)).decode("utf-8")


def _load_env_file(path: pathlib.Path) -> dict:
    vals = {}
    try:
        for raw in path.read_text().splitlines():
            line = raw.strip()
            if not line or line.startswith("#") or "=" not in line:
                continue
            k, v = line.split("=", 1)
            vals[k.strip()] = v.strip().strip('"').strip("'")
    except OSError:
        pass
    return vals


def get_config() -> tuple[str, str]:
    merged = {}
    for p in (HERTIX_DIR / ".env.local", HERTIX_DIR / ".env", DATA_DIR / ".env"):
        merged.update(_load_env_file(p))
    url = (
        os.environ.get("SUPABASE_URL")
        or os.environ.get("VITE_SUPABASE_URL")
        or merged.get("SUPABASE_URL")
        or merged.get("VITE_SUPABASE_URL")
        or ""
    ).rstrip("/")
    key = (
        os.environ.get("SUPABASE_PUBLISHABLE_KEY")
        or os.environ.get("VITE_SUPABASE_PUBLISHABLE_KEY")
        or merged.get("SUPABASE_PUBLISHABLE_KEY")
        or merged.get("VITE_SUPABASE_PUBLISHABLE_KEY")
        or ""
    )
    return url, key


def is_configured() -> bool:
    url, key = get_config()
    return bool(url and key)


def _req(
    url: str,
    key: str,
    method: str = "GET",
    body: dict | None = None,
    token: str | None = None,
    timeout: int = 15,
) -> dict | list:
    headers = {"apikey": key, "Accept": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    data = None
    if body is not None:
        headers["Content-Type"] = "application/json"
        data = json.dumps(body).encode("utf-8")
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            raw = r.read().decode("utf-8")
            return json.loads(raw) if raw else {}
    except urllib.error.HTTPError as e:
        msg = e.read().decode("utf-8", "replace")
        try:
            err = json.loads(msg)
            detail = err.get("error_description") or err.get("msg") or err.get("message") or msg
        except ValueError:
            detail = msg or f"HTTP {e.code}"
        raise RuntimeError(detail) from None


def _google_enabled(url: str, key: str) -> bool:
    try:
        s = _req(f"{url}/auth/v1/settings", key, "GET", timeout=3)
        return bool((s.get("external") or {}).get("google")) if isinstance(s, dict) else False
    except Exception:
        return False


def load_session() -> dict | None:
    try:
        return json.loads(SESSION_FILE.read_text())
    except (OSError, ValueError):
        return None


def save_session(sess: dict) -> None:
    DATA_DIR.mkdir(parents=True, exist_ok=True)
    tmp = SESSION_FILE.with_suffix(".tmp")
    tmp.write_text(json.dumps(sess, indent=2))
    os.chmod(tmp, 0o600)
    tmp.replace(SESSION_FILE)


def clear_session() -> None:
    try:
        SESSION_FILE.unlink()
    except FileNotFoundError:
        pass


def account_summary(sess: dict | None = None) -> dict:
    """Return display-safe account metadata for the TUI header and Settings tab."""
    s = sess if sess is not None else load_session()
    if not s or not s.get("access_token"):
        return {
            "signed_in": False,
            "email": "Not signed in (Offline)",
            "name": "",
            "provider": "Offline",
        }
    user = s.get("user") or {}
    meta = user.get("user_metadata") or {}
    app_meta = user.get("app_metadata") or {}
    email = user.get("email") or meta.get("email") or "Signed in"
    name = meta.get("full_name") or meta.get("name") or ""
    raw_provider = str(app_meta.get("provider") or "email").lower()
    provider = {"google": "Google OAuth", "email": "Email"}.get(raw_provider, raw_provider.title())
    return {
        "signed_in": True,
        "email": email,
        "name": name,
        "provider": provider,
    }


def ensure_valid_session() -> dict | None:
    url, key = get_config()
    if not url or not key:
        return None
    sess = load_session()
    if not sess or not sess.get("access_token"):
        return None
    expires_at = sess.get("expires_at") or 0
    if expires_at and time.time() < float(expires_at) - 60:
        return sess
    refresh = sess.get("refresh_token")
    if not refresh:
        return None
    try:
        res = _req(f"{url}/auth/v1/token?grant_type=refresh_token", key, "POST", {"refresh_token": refresh})
        if isinstance(res, dict) and res.get("access_token"):
            res.setdefault("expires_at", time.time() + float(res.get("expires_in") or 3600))
            save_session(res)
            return res
    except Exception:
        pass
    return None


def _pkce_pair() -> tuple[str, str]:
    verifier = secrets.token_urlsafe(48)
    digest = hashlib.sha256(verifier.encode("ascii")).digest()
    challenge = base64.urlsafe_b64encode(digest).rstrip(b"=").decode("ascii")
    return verifier, challenge


def _oauth_login(url: str, key: str, provider: str) -> dict:
    verifier, challenge = _pkce_pair()
    params = urllib.parse.urlencode({
        "provider": provider,
        "redirect_to": OAUTH_REDIRECT,
        "code_challenge": challenge,
        "code_challenge_method": "s256",
    })
    auth_url = f"{url}/auth/v1/authorize?{params}"
    result: dict = {}
    done = threading.Event()

    class Handler(http.server.BaseHTTPRequestHandler):
        def do_GET(self):
            parsed = urllib.parse.urlparse(self.path)
            if parsed.path != "/auth/callback":
                self.send_response(404)
                self.end_headers()
                return
            qs = urllib.parse.parse_qs(parsed.query)
            result["code"] = (qs.get("code") or [None])[0]
            result["error"] = (qs.get("error_description") or qs.get("error") or [None])[0]
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.end_headers()
            if result["error"]:
                msg = html.escape(str(result["error"]))
                body = (
                    f"<html><body style='background:#0a0a0b;color:#e4e4e6;font-family:sans-serif;padding:40px'>"
                    f"<h2 style='color:#f87171'>Hertix Sign-In Failed</h2><p>{msg}</p>"
                    f"<p>Return to your terminal for details.</p></body></html>"
                ).encode("utf-8")
            else:
                body = (
                    b"<html><body style='background:#0a0a0b;color:#e4e4e6;font-family:sans-serif;padding:40px'>"
                    b"<h2>Hertix Sign-In Complete</h2><p>You can close this tab and return to your terminal.</p>"
                    b"</body></html>"
                )
            self.wfile.write(body)
            done.set()

        def log_message(self, *_args):
            pass

    srv = http.server.HTTPServer(("127.0.0.1", OAUTH_PORT), Handler)
    srv.timeout = 1.0
    t = threading.Thread(target=lambda: [srv.handle_request() for _ in range(300) if not done.is_set()], daemon=True)
    t.start()
    print(f"\nOpening browser for {provider.title()} sign-in...")
    print(f"If it doesn't open, visit:\n  {auth_url}\n")
    subprocess.Popen(["xdg-open", auth_url], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    if not done.wait(300):
        srv.server_close()
        raise RuntimeError("OAuth sign-in timed out.")
    srv.server_close()
    if result.get("error"):
        raise RuntimeError(result["error"])
    code = result.get("code")
    if not code:
        raise RuntimeError("No authorization code received.")
    res = _req(f"{url}/auth/v1/token?grant_type=pkce", key, "POST", {"auth_code": code, "code_verifier": verifier})
    if not isinstance(res, dict) or not res.get("access_token"):
        raise RuntimeError("Failed to exchange OAuth code.")
    res.setdefault("expires_at", time.time() + float(res.get("expires_in") or 3600))
    save_session(res)
    return res


def _read_menu_key() -> str:
    fd = sys.stdin.fileno()
    old = termios.tcgetattr(fd)
    try:
        tty.setraw(fd)
        ch = sys.stdin.read(1)
        if ch == "\x1b":
            seq = sys.stdin.read(2)
            if seq == "[A":
                return "UP"
            if seq == "[B":
                return "DOWN"
            return "ESC"
        if ch in ("\r", "\n"):
            return "ENTER"
        if ch == "\x03":
            raise KeyboardInterrupt
        return ch
    finally:
        termios.tcsetattr(fd, termios.TCSADRAIN, old)


def _select_login_method(options: list[str], note: str = "") -> int:
    idx = 0
    _clear_kitty_logo()
    sys.stdout.write("\033[2J\033[H")
    sys.stdout.flush()
    if not _print_kitty_logo():
        print(_render_logo())
    print("\nWelcome to \033[38;2;192;132;252mHertix CLI\033[0m. You are currently not signed in.\n")
    if note:
        print(f"\033[33m{note}\033[0m\n")
    print("Select login method:")
    total_menu_lines = len(options) + 2

    def _draw(first=False):
        if not first:
            sys.stdout.write(f"\033[{total_menu_lines}A")
        for i, label in enumerate(options):
            prefix = "\033[38;2;236;72;153m>\033[0m " if i == idx else "  "
            sys.stdout.write(f"\r\033[K{prefix}{i + 1}. {label}\n")
        sys.stdout.write("\r\033[K\n")
        sys.stdout.write("\r\033[K\033[2m[Use arrow keys to navigate, Enter to select]\033[0m\n")
        sys.stdout.flush()

    _draw(first=True)
    while True:
        k = _read_menu_key()
        if k in ("UP", "k"):
            idx = (idx - 1) % len(options)
            _draw()
        elif k in ("DOWN", "j"):
            idx = (idx + 1) % len(options)
            _draw()
        elif k in ("1", "2", "3", "4") and int(k) <= len(options):
            return int(k) - 1
        elif k == "ENTER":
            return idx
        elif k in ("ESC", "q"):
            return len(options) - 1


def _project_ref(url: str) -> str:
    host = urllib.parse.urlparse(url).hostname or ""
    return host.split(".", 1)[0] if host.endswith(".supabase.co") else ""


def interactive_login() -> dict | None:
    """Antigravity-style terminal login prompt before launching Hertix TUI."""
    url, key = get_config()
    if not url or not key or not sys.stdin.isatty():
        return None

    google_ready = _google_enabled(url, key)
    options = [
        "Google OAuth" if google_ready else "Google OAuth (enable in Supabase Dashboard)",
        "Email & Password",
        "Email One-Time Code (OTP)",
        "Continue Offline (local songs only)",
    ]
    note = ""
    while True:
        try:
            sel = _select_login_method(options, note=note)
        except (EOFError, KeyboardInterrupt):
            _clear_kitty_logo()
            return None
        _clear_kitty_logo()

        if sel == 3:
            return None
        try:
            if sel == 0:
                if not _google_enabled(url, key):
                    ref = _project_ref(url)
                    dash = f"https://supabase.com/dashboard/project/{ref}/auth/providers" if ref else "Supabase Dashboard → Authentication → Providers"
                    note = (
                        f"Google OAuth is disabled on this Supabase project. Enable Google at:\n"
                        f"  {dash}\n"
                        f"  and add {OAUTH_REDIRECT} under URL Configuration → Redirect URLs."
                    )
                    continue
                res = _oauth_login(url, key, "google")
                user_email = (res.get("user") or {}).get("email") or "Google user"
                print(f"\nSigned in as {user_email}.")
                return res
            if sel == 1:
                email = input("\nEmail: ").strip()
                pwd = getpass.getpass("Password: ")
                res = _req(f"{url}/auth/v1/token?grant_type=password", key, "POST", {"email": email, "password": pwd})
                res.setdefault("expires_at", time.time() + float(res.get("expires_in") or 3600))
                save_session(res)
                print(f"Signed in as {email}.")
                return res
            if sel == 2:
                email = input("\nEmail: ").strip()
                _req(f"{url}/auth/v1/otp", key, "POST", {"email": email, "create_user": False})
                code = input("Enter 6-digit email code: ").strip()
                res = _req(f"{url}/auth/v1/verify", key, "POST", {"email": email, "token": code, "type": "email"})
                res.setdefault("expires_at", time.time() + float(res.get("expires_in") or 3600))
                save_session(res)
                print(f"Signed in as {email}.")
                return res
        except Exception as e:
            note = f"Sign-in failed: {e}"


def sync_cloud_songs(sess: dict) -> int:
    """Download any ready cloud_objects not yet cached locally and merge into library."""
    url, key = get_config()
    token = sess.get("access_token")
    if not url or not key or not token:
        return 0
    try:
        objs = _req(
            f"{url}/rest/v1/cloud_objects?select=*&status=eq.ready&order=id",
            key,
            "GET",
            token=token,
        )
    except Exception as e:
        print(f"Cloud sync skipped: {e}")
        return 0
    if not isinstance(objs, list) or not objs:
        return 0

    CLOUD_CACHE_DIR.mkdir(parents=True, exist_ok=True)
    new_tracks = []
    for obj in objs:
        oid = obj.get("id") or ""
        name = os.path.basename(obj.get("display_name") or obj.get("object_path") or f"{oid}.mp3")
        safe = "".join(c if c.isalnum() or c in "._- " else "_" for c in name)
        dest = CLOUD_CACHE_DIR / f"{oid}_{safe}"
        if not dest.exists():
            obj_path = urllib.parse.quote(obj.get("object_path") or "", safe="/")
            try:
                signed = _req(
                    f"{url}/storage/v1/object/sign/music-private/{obj_path}",
                    key,
                    "POST",
                    {"expiresIn": 3600},
                    token=token,
                )
                signed_url = signed.get("signedURL") or signed.get("signedUrl")
                if not signed_url:
                    continue
                if signed_url.startswith("/"):
                    signed_url = f"{url}/storage/v1{signed_url}"
                req = urllib.request.Request(signed_url)
                with urllib.request.urlopen(req, timeout=60) as r:
                    tmp = dest.with_suffix(".part")
                    tmp.write_bytes(r.read())
                    tmp.replace(dest)
            except Exception:
                continue
        if dest.exists():
            new_tracks.append(make_track(str(dest)))

    if new_tracks:
        lib = load_library()
        added = merge_tracks(lib, new_tracks)
        save_library(lib)
        return added
    return 0
