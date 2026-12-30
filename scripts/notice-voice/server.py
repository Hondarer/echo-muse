#!/usr/bin/env python3
"""Turns the texts that Echo Muse uploads into speech with the voice of Muse. Runs on the VM of Muse, without a chat.

KEY is the SHA-256 of the ID of the voice, a line feed and the text.
in/KEY.txt     the text to speak, uploaded by the device (UTF-8)
out/KEY.mp3    the speech, or out/KEY.err if it failed. Removed after an hour, because the device keeps its own copy.
status.json    {"alive": epoch seconds, "voice": ID of the voice}
Texts are removed as soon as they are read, and never logged.
"""
import fcntl, hashlib, json, os, pathlib, re, subprocess, sys, time

TTS = "/opt/hatch/bin/tts"
VOICE = pathlib.Path.home() / "user/voice.json"
BASE = pathlib.Path(__file__).resolve().parent
IN, OUT, STATUS = BASE / "in", BASE / "out", BASE / "status.json"
KEY = re.compile(r"[0-9a-f]{64}\.txt")
MAX_BYTES, TOO_OLD, KEEP, STATUS_EVERY, POLL = 4000, 60, 3600, 20, 0.2
UPLOAD = 2  # Seconds for a text to become complete.


def replace(path, data):
    part = path.with_name(path.name + ".part")
    part.write_bytes(data)
    os.replace(part, path)


def voice():
    try:
        return str(json.loads(VOICE.read_text("utf-8"))["voice_id"])
    except (OSError, ValueError, KeyError, TypeError):
        return ""


def age(path):
    """Seconds since the file was written. Files that vanish meanwhile count as old."""
    try:
        return time.time() - path.lstat().st_mtime
    except OSError:
        return TOO_OLD + 1


def take(path):
    """The text, None if it is not complete yet, or an empty one if it is of no use. Then the file is gone."""
    data = b""
    if path.is_file() and not path.is_symlink() and path.stat().st_size <= MAX_BYTES and age(path) <= TOO_OLD:
        data = path.read_bytes()
        # Another key means a part of the text, or another voice than the device expects.
        if hashlib.sha256(voice().encode() + b"\n" + data).hexdigest() != path.stem:
            if age(path) < UPLOAD:
                return None
            data = b""
    path.unlink()
    return data


def speak(path):
    """Returns whether there was something to do."""
    key = path.stem
    part = OUT / (key + ".part.mp3")
    try:
        data = take(path)
        if data is None:
            return False
        if data:
            done = subprocess.run(
                [TTS, "speak", "--voice", "default", "--language", "ja", "--format", "mp3", "--timeout-secs", "20",
                 "--output", str(part), "--text-stdin"],
                input=data, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=30)
            if done.returncode == 0 and part.stat().st_size > 0:
                os.replace(part, OUT / (key + ".mp3"))
                return True
    except (OSError, subprocess.SubprocessError):
        pass
    part.unlink(missing_ok=True)
    replace(OUT / (key + ".err"), b"failed")
    return True


def clean():
    for file in OUT.iterdir():
        try:
            if time.time() - file.stat().st_mtime > KEEP:
                file.unlink()
        except OSError:
            pass


def main():
    IN.mkdir(exist_ok=True)
    OUT.mkdir(exist_ok=True)
    lock = open(BASE / "lock", "w")
    try:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except OSError:
        return  # It runs already.
    told = 0.0
    while True:
        if not 0 <= time.time() - told < STATUS_EVERY:
            told = time.time()
            replace(STATUS, json.dumps({"alive": int(told), "voice": voice()}).encode())
            clean()
        # The latest first.
        waiting = sorted((f for f in IN.iterdir() if KEY.fullmatch(f.name)), key=age)
        if not any(speak(f) for f in waiting):
            time.sleep(POLL)


if __name__ == "__main__":
    sys.exit(main())
