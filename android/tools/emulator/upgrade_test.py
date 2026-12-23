#!/usr/bin/env python3
"""Upgrade test: an Earshot v1.0.0 library must survive the update to the newest build.

Runs on an emulator in GitHub Actions (.github/workflows/emulator.yml). It does what a friend's phone does:
install the published v1.0.0 APK, use it, then install the new release build over it.

  1. Install and open v1.0.0, so the app itself creates its database (version 11).
  2. Fill that database with a MADE-UP library that uses every table and every column, open v1.0.0 again
     and check it shows the library.
  3. Install the new build over it and open it.
  4. Check: no crash; the library shows on screen; the database is at the new version and passes SQLite's
     integrity check; every row and every value from before is unchanged; the download and settings are
     still there; and the safety copy taken before the upgrade is complete.

Both APKs must be signed with the same key and the emulator image must allow `adb root` (not a Play image).
The app's data is replaced, so it refuses to run on anything but an emulator.

  python3 upgrade_test.py --old earshot-1.0.0.apk --new app-release.apk --version 18 --out results/
  python3 upgrade_test.py --self-test      # checks the comparison itself, no emulator needed
"""
import argparse
import re
import sqlite3
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from contextlib import closing
from pathlib import Path

PKG = "com.jpollack.earshot"
ACTIVITY = f"{PKG}/com.earshot.app.ui.MainActivity"
DATA = f"/data/data/{PKG}"
DB = f"{DATA}/databases/earshot.db"
SETTINGS = f"{DATA}/shared_prefs/settings.xml"
SAFETY = f"{DATA}/no_backup/library-safety"
OLD_VERSION = 11  # the database version in v1.0.0
DOWNLOAD_NAME = "seed-download.mp3"
# The same file: as the app sees it, and where root can write it.
DOWNLOAD_APP_PATH = f"/storage/emulated/0/Android/data/{PKG}/files/episodes/{DOWNLOAD_NAME}"
MEDIA_DIR = f"/data/media/0/Android/data/{PKG}"
SEED_SETTINGS = {"speed": ("float", "1.5"), "ad_skip": ("string", "off")}


class Failed(Exception):
    pass


# ---- The made-up library ----

def made_up_library(now):
    """Table -> rows for a version 11 database. Each row names every column (checked by [fill])."""
    hour, day = 3_600_000, 86_400_000

    def podcast(id, title, **over):
        return {
            "id": id, "feedUrl": f"https://feeds.example.invalid/{id}.xml", "title": title,
            "author": f"Made-up Author {id}", "description": f"About {title}",
            "imageUrl": f"https://img.example.invalid/{id}.jpg", "lastRefreshedAt": now - hour, "sortOrder": 0,
            "subscribed": 1, "speed": None, "smartSpeed": None, "voiceBoost": None, "skipBackMs": None,
            "skipForwardMs": None, "pinned": 0, "dirty": 0, "changedAt": now - day, "newEpisodeAction": None,
            "includeWords": None, "excludeWords": None, "minMinutes": None, "maxMinutes": None, "inboxDays": None,
            "inboxKeep": None, "fundingUrl": None, "fundingText": None, "personsJson": None, "complete": 0,
            "adTrim": None, **over,
        }

    def episode(id, podcast_id, title, **over):
        return {
            "id": id, "podcastId": podcast_id, "guid": f"guid-{id}", "title": title,
            "description": f"<p>Notes for {title}</p>", "pubDate": now - 3 * day,
            "audioUrl": f"https://audio.example.invalid/{id}.mp3", "mimeType": "audio/mpeg",
            "durationMs": 1_800_000, "imageUrl": None, "chaptersUrl": None, "transcriptUrl": None,
            "transcriptType": None, "positionMs": 0, "played": 0, "lastPlayedAt": 0, "downloadState": 0,
            "downloadProgress": 0, "localPath": None, "downloadedAt": 0, "inInbox": 0, "queuePosition": None,
            "timeSavedMs": 0, "dirty": 0, "changedAt": 0, "season": None, "episodeNo": None, "personsJson": None,
            "feedDurationMs": 1_790_000, "skippedChapters": None, **over,
        }

    persons = '[{"name":"Robin Example","role":"host"}]'
    podcasts = [
        podcast(1, "Aardvark Almanac", pinned=1, dirty=1, speed=1.7, smartSpeed=1, voiceBoost=0, skipBackMs=10_000,
                skipForwardMs=45_000, newEpisodeAction="queue_last", includeWords="burrow,ants",
                excludeWords="rerun", minMinutes=5, maxMinutes=90, inboxDays=14, inboxKeep=3,
                fundingUrl="https://fund.example.invalid", fundingText="Support the show", personsJson=persons,
                adTrim="start"),
        podcast(2, "Beacon Hill Banter", pinned=1),
        podcast(3, "Café “Crème” & Co. 日本語", complete=1, sortOrder=4),
        podcast(4, "Dormant Dispatch", subscribed=0),  # unsubscribed, kept for its queued episode
    ]
    # The queue is numbered 0, 1, 2... as the app keeps it; it renumbers anything else when it starts.
    episodes = [
        episode("a1", 1, "Aardvark One", queuePosition=0, positionMs=605_000, lastPlayedAt=now - hour,
                downloadState=3, downloadProgress=100, localPath=DOWNLOAD_APP_PATH, downloadedAt=now - 2 * hour,
                timeSavedMs=42_000, dirty=1, changedAt=now - hour, season=2, episodeNo=7.5, personsJson=persons,
                chaptersUrl="https://x.example.invalid/a1.json", transcriptUrl="https://x.example.invalid/a1.vtt",
                transcriptType="text/vtt", imageUrl="https://img.example.invalid/a1.jpg",
                skippedChapters="[60000,120000]"),
        episode("b1", 2, "Beacon One", queuePosition=1),
        episode("d1", 4, "Dormant One", queuePosition=2),
        episode("a2", 1, "Aardvark Two", played=1, positionMs=1_800_000, lastPlayedAt=now - 2 * day),
        episode("b2", 2, "Beacon Two", positionMs=333_000, lastPlayedAt=now - day),  # Continue listening
        episode("c1", 3, "Café One", inInbox=1, pubDate=now - 2 * hour),
        episode("c2", 3, "Café Two", inInbox=1, pubDate=now - day),
    ]
    # Enough ordinary episodes that a rebuilt table or a lost batch would show.
    episodes += [episode(f"bulk{i:04d}", 1 + i % 3, f"Back catalogue {i}", played=i % 2, pubDate=now - (40 + i) * day)
                 for i in range(1500)]
    segments = '[{"s":0,"e":4000,"t":"Hello burrow","sp":"Robin"},{"s":4000,"e":9000,"t":"Ants again"}]'
    return {
        "podcasts": podcasts,
        "episodes": episodes,
        "transcripts": [
            {"episodeId": "a1", "source": "gemini", "timed": 1, "segmentsJson": segments,
             "plain": "hello burrow ants again", "dirty": 1, "changedAt": now - hour},
            {"episodeId": "b1", "source": "feed", "timed": 0, "segmentsJson": '[{"s":0,"e":0,"t":"One block"}]',
             "plain": "one block", "dirty": 0, "changedAt": 0},
        ],
        "bookmarks": [
            {"id": "bm1", "episodeId": "a1", "feedUrl": "https://feeds.example.invalid/1.xml",
             "episodeTitle": "Aardvark One", "podcastTitle": "Aardvark Almanac",
             "imageUrl": "https://img.example.invalid/a1.jpg", "audioUrl": "https://audio.example.invalid/a1.mp3",
             "positionMs": 5000, "startMs": 4000, "endMs": 9000, "note": "It's a “quoted” note\nwith two lines",
             "title": "Ants again", "createdAt": now - hour, "deleted": 0, "dirty": 1, "changedAt": now - hour},
            # From an episode that has left the library: bookmarks outlive their episodes.
            {"id": "bm2", "episodeId": "gone", "feedUrl": "", "episodeTitle": "Long gone", "podcastTitle": "Old show",
             "imageUrl": None, "audioUrl": None, "positionMs": 1, "startMs": 0, "endMs": 2, "note": "", "title": None,
             "createdAt": now - 90 * day, "deleted": 0, "dirty": 0, "changedAt": now - 90 * day},
        ],
        "playlists": [
            {"id": "pl1", "name": "Short ones", "position": 0,
             "filtersJson": '{"status":"unplayed","maxMinutes":45,"keywords":"one","limit":50}',
             "deleted": 0, "dirty": 1, "changedAt": now - hour},
        ],
        "listens": [
            {"id": f"l{i}", "episodeId": "a2", "feedUrl": "https://feeds.example.invalid/1.xml",
             "podcastTitle": "Aardvark Almanac", "episodeTitle": "Aardvark Two", "startedAt": now - (i + 1) * day,
             "endedAt": now - (i + 1) * day + 600_000, "listenedMs": 600_000, "fromMs": 0, "toMs": 900_000,
             "speed": 1.5, "device": ("phone", "car", "web")[i % 3], "dirty": 1, "changedAt": now - (i + 1) * day}
            for i in range(30)
        ],
        "episode_ai": [
            {"episodeId": "a1", "kind": "summary", "dataJson": '{"summary":"Ants.","points":[]}', "model": "made-up",
             "createdAt": now - hour, "changedAt": now - hour},
        ],
    }


def tables(db):
    skip = ("android_metadata", "room_master_table")
    names = [r[0] for r in db.execute("SELECT name FROM sqlite_master WHERE type = 'table'")]
    return [n for n in names if n not in skip and not n.startswith("sqlite_")]


def columns(db, table):
    return [r[1] for r in db.execute(f"PRAGMA table_info(`{table}`)")]


def fill(path, library):
    """Writes [library] into the database v1.0.0 made. Refuses to leave out a table or a column."""
    with closing(sqlite3.connect(path)) as db:
        db.execute("PRAGMA foreign_keys = ON")
        version = db.execute("PRAGMA user_version").fetchone()[0]
        if version != OLD_VERSION:
            raise Failed(f"v1.0.0 made a version {version} database; expected {OLD_VERSION}")
        if set(tables(db)) != set(library):
            raise Failed(f"The made-up library doesn't match v1.0.0's tables: {set(tables(db)) ^ set(library)}")
        for table in library:  # podcasts come before episodes
            cols = columns(db, table)
            db.execute(f"DELETE FROM `{table}`")
            for row in library[table]:
                if set(row) != set(cols):
                    raise Failed(f"{table}: made-up row and v1.0.0's columns differ: {set(row) ^ set(cols)}")
                db.execute(f"INSERT INTO `{table}` ({','.join(f'`{c}`' for c in cols)}) "
                           f"VALUES ({','.join('?' * len(cols))})", [row[c] for c in cols])
        db.commit()
        db.execute("PRAGMA journal_mode = DELETE").fetchone()  # one file, no write-ahead log


# ---- Comparing before and after ----

def compare(before_path, after_path, new_version):
    """Everything in [before_path] must still be in [after_path], value for value. Returns the problems found."""
    problems = []
    with closing(sqlite3.connect(before_path)) as before, closing(sqlite3.connect(after_path)) as after:
        version = after.execute("PRAGMA user_version").fetchone()[0]
        if version != new_version:
            problems.append(f"database version is {version}, expected {new_version}")
        integrity = [r[0] for r in after.execute("PRAGMA integrity_check")]
        if integrity != ["ok"]:
            problems.append(f"integrity check: {integrity[:3]}")
        broken = after.execute("PRAGMA foreign_key_check").fetchall()
        if broken:
            problems.append(f"{len(broken)} episodes point at a missing podcast")
        for table in tables(before):
            if table not in tables(after):
                problems.append(f"table {table} is gone")
                continue
            info = before.execute(f"PRAGMA table_info(`{table}`)").fetchall()
            cols = [r[1] for r in info]
            missing = set(cols) - set(columns(after, table))
            if missing:
                problems.append(f"{table}: columns gone: {sorted(missing)}")
                cols = [c for c in cols if c not in missing]
            key = [r[1] for r in sorted(info, key=lambda r: r[5]) if r[5] > 0]
            if not set(key) <= set(cols):
                continue

            def rows(db):
                names = ",".join(f"`{c}`" for c in cols)
                return {tuple(r[cols.index(k)] for k in key): r for r in db.execute(f"SELECT {names} FROM `{table}`")}

            old, new = rows(before), rows(after)
            lost, added = old.keys() - new.keys(), new.keys() - old.keys()
            if lost:
                problems.append(f"{table}: {len(lost)} of {len(old)} rows lost, e.g. {sorted(lost)[:3]}")
            if added:
                problems.append(f"{table}: {len(added)} unexpected rows, e.g. {sorted(added)[:3]}")
            changed = [(k, c, a, b) for k in old.keys() & new.keys()
                       for c, a, b in zip(cols, old[k], new[k]) if a != b]
            for k, c, a, b in sorted(changed, key=str)[:10]:
                problems.append(f"{table} {k}: {c} was {a!r}, now {b!r}")
            if len(changed) > 10:
                problems.append(f"{table}: {len(changed)} changed values in all")
    return problems


# ---- The emulator ----

def run(*args, check=True, binary=False):
    p = subprocess.run(args, capture_output=True, timeout=300)
    if check and p.returncode != 0:
        raise Failed(f"{' '.join(args)} failed: {(p.stderr or p.stdout).decode(errors='replace').strip()}")
    return p.stdout if binary else p.stdout.decode(errors="replace").strip()


def shell(command, check=True):
    return run("adb", "shell", command, check=check)


def step(text):
    print(f"\n== {text}", flush=True)


def prepare_device():
    if shell("getprop ro.kernel.qemu") != "1" and shell("getprop ro.boot.qemu") != "1":
        raise Failed("This isn't an emulator. The test replaces Earshot's data, so it only runs on one.")
    # adb restarts itself to become root and drops the connection meanwhile, so ask until it is.
    for _ in range(30):
        run("adb", "root", check=False)
        run("adb", "wait-for-device")
        if shell("id -u", check=False) == "0":
            break
        time.sleep(2)
    else:
        raise Failed("adb root didn't work (use a google_apis or default image, not google_apis_playstore)")
    # Offline: nothing made-up leaves the emulator, and a feed refresh can't change the library mid-test.
    shell("cmd connectivity airplane-mode enable")


def open_app():
    shell("logcat -b crash -c", check=False)
    shell(f"am start -W -n {ACTIVITY}")


def close_app():
    shell(f"am force-stop {PKG}")
    time.sleep(1)


def check_no_crash(which):
    crash = run("adb", "logcat", "-d", "-b", "crash", "-v", "brief")
    if f"Process: {PKG}" in crash:
        raise Failed(f"{which} crashed:\n{crash[:4000]}")
    if not shell(f"pidof {PKG}", check=False):
        raise Failed(f"{which} isn't running any more")


def screen_text():
    shell("uiautomator dump /data/local/tmp/ui.xml", check=False)
    xml = shell("cat /data/local/tmp/ui.xml", check=False)
    shell("rm -f /data/local/tmp/ui.xml", check=False)
    try:
        nodes = ET.fromstring(xml).iter("node")
    except ET.ParseError:
        return ""
    return "\n".join(f"{n.get('text', '')}\n{n.get('content-desc', '')}" for n in nodes)


def wait_for_library(which, titles, out, seconds=90):
    """The library is on screen when any made-up title is. A screenshot is kept either way."""
    deadline = time.time() + seconds
    try:
        while time.time() < deadline:
            check_no_crash(which)
            text = screen_text()
            found = [t for t in titles if t in text]
            if found:
                print(f"{which} shows: {', '.join(found)}")
                return
            time.sleep(3)
        raise Failed(f"{which} opened, but none of the made-up shows or episodes appeared on screen")
    finally:
        name = re.sub(r"\W+", "-", which.lower()).strip("-")
        (out / f"{name}.png").write_bytes(run("adb", "exec-out", "screencap", "-p", check=False, binary=True))


def pull_db(remote, local):
    for suffix in ("", "-wal"):
        target = Path(str(local) + suffix)
        target.unlink(missing_ok=True)
        if shell(f"ls {remote}{suffix}", check=False).endswith(suffix or ".db"):
            run("adb", "pull", remote + suffix, str(target))
    if not local.exists():
        raise Failed(f"{remote} isn't there")
    with closing(sqlite3.connect(local)) as db:
        db.execute("PRAGMA journal_mode = DELETE").fetchone()  # folds the write-ahead log in


def push_as_app(local, remote):
    owner = shell(f"stat -c %u:%g {DATA}")
    run("adb", "push", str(local), remote)
    shell(f"chown {owner} {remote} && chmod 660 {remote} && restorecon {remote}")


def seed_settings(work):
    local = work / "settings.xml"
    local.unlink(missing_ok=True)
    if shell(f"ls {SETTINGS}", check=False) == SETTINGS:
        run("adb", "pull", SETTINGS, str(local))
        root = ET.parse(local).getroot()
    else:
        owner = shell(f"stat -c %u:%g {DATA}")
        shell(f"mkdir -p {DATA}/shared_prefs && chown {owner} {DATA}/shared_prefs && chmod 771 {DATA}/shared_prefs")
        root = ET.Element("map")
    for name, (kind, value) in SEED_SETTINGS.items():
        for old in [e for e in root if e.get("name") == name]:
            root.remove(old)
        e = ET.SubElement(root, kind, name=name)
        if kind == "string":
            e.text = value
        else:
            e.set("value", value)
    ET.ElementTree(root).write(local, encoding="utf-8", xml_declaration=True)
    push_as_app(local, SETTINGS)


def read_settings(work):
    local = work / "settings-after.xml"
    run("adb", "pull", SETTINGS, str(local))
    return {e.get("name"): (e.tag, e.text if e.tag == "string" else e.get("value")) for e in ET.parse(local).getroot()}


def seed_download():
    """Not real audio on purpose: the new build must also cope with a queue head it can't play, without moving its place."""
    uid = shell(f"stat -c %u {DATA}")
    shell(f"mkdir -p {MEDIA_DIR}/files/episodes && head -c 65536 /dev/urandom > {MEDIA_DIR}/files/episodes/{DOWNLOAD_NAME}"
          f" && chown -R {uid}:ext_data_rw {MEDIA_DIR} && restorecon -R {MEDIA_DIR}")
    return shell(f"sha256sum {MEDIA_DIR}/files/episodes/{DOWNLOAD_NAME}").split()[0]


def upgrade_test(old_apk, new_apk, new_version, out):
    out.mkdir(parents=True, exist_ok=True)
    library = made_up_library(int(time.time() * 1000))
    titles = [r["title"] for t in ("podcasts", "episodes") for r in library[t] if not r["title"].startswith("Back")]
    prepare_device()

    step("Install v1.0.0 and let it create its database")
    run("adb", "uninstall", PKG, check=False)
    run("adb", "install", "-g", old_apk)
    open_app()
    time.sleep(10)
    check_no_crash("v1.0.0 (empty)")
    close_app()

    step("Fill it with the made-up library and check v1.0.0 shows it")
    seed = out / "seed.db"
    pull_db(DB, seed)
    fill(seed, library)
    shell(f"rm -f {DB}-wal {DB}-shm {DB}-journal")
    push_as_app(seed, DB)
    seed_settings(out)
    download_hash = seed_download()
    open_app()
    wait_for_library("v1.0.0", titles, out)
    close_app()
    before = out / "before.db"
    pull_db(DB, before)
    # If v1.0.0 itself changed the seed, the seed isn't a library it could have made: fix the seed.
    problems = compare(seed, before, OLD_VERSION)
    if problems:
        raise Failed("v1.0.0 changed the made-up library:\n  " + "\n  ".join(problems))

    step("Install the new build over it")
    run("adb", "install", "-r", "-g", new_apk)
    open_app()
    wait_for_library("New build", titles, out)
    time.sleep(10)  # start-up jobs (download cleanup and so on) get their chance to do harm
    check_no_crash("New build")
    close_app()

    step("Compare the library before and after")
    after = out / "after.db"
    pull_db(DB, after)
    problems = compare(before, after, new_version)

    settings = read_settings(out)
    for name, expected in SEED_SETTINGS.items():
        if settings.get(name) != expected:
            problems.append(f"setting {name} was {expected}, now {settings.get(name)}")
    if download_hash not in shell(f"sha256sum {MEDIA_DIR}/files/episodes/{DOWNLOAD_NAME}", check=False):
        problems.append("the downloaded episode's file is gone or changed")

    copies = shell(f"ls {SAFETY}", check=False).split()
    copies = [c for c in copies if re.fullmatch(rf"earshot-v{OLD_VERSION}-\d+-before-upgrade\.db", c)]
    if len(copies) == 1:
        copy = out / "safety-copy.db"
        pull_db(f"{SAFETY}/{copies[0]}", copy)
        problems += [f"safety copy: {p}" for p in compare(before, copy, OLD_VERSION)]
    else:
        problems.append(f"expected one safety copy from before the upgrade, found {copies}")

    step("Open the new build a second time")
    open_app()
    wait_for_library("New build again", titles, out)
    close_app()

    if problems:
        raise Failed("The upgrade changed the library:\n  " + "\n  ".join(problems))
    counts = ", ".join(f"{len(rows)} {table}" for table, rows in library.items())
    print(f"\nPASSED: version {OLD_VERSION} to {new_version}, nothing lost or changed ({counts}).")


# ---- Self-test: the comparison must notice damage ----

def self_test():
    import tempfile
    library = made_up_library(1_800_000_000_000)

    def make(path, damage=()):
        path.unlink(missing_ok=True)
        with closing(sqlite3.connect(path)) as db:
            for table, rows in library.items():
                key = "episodeId, kind" if table == "episode_ai" else next(iter(rows[0]))
                db.execute(f"CREATE TABLE {table} ({', '.join(rows[0])}, PRIMARY KEY ({key}))")
            db.execute(f"PRAGMA user_version = {OLD_VERSION}")
            db.commit()
        fill(path, library)
        with closing(sqlite3.connect(path)) as db:
            for sql in damage:
                db.execute(sql)
            db.commit()
        return path

    with tempfile.TemporaryDirectory() as tmp:
        before = make(Path(tmp) / "before.db")

        def problems(*damage):
            return compare(before, make(Path(tmp) / "after.db", ("PRAGMA user_version = 18", *damage)), 18)

        assert problems() == [], problems()
        assert problems("ALTER TABLE podcasts ADD COLUMN serial INTEGER NOT NULL DEFAULT 0") == []
        assert any("rows lost" in p for p in problems("DELETE FROM episodes WHERE id = 'd1'"))
        assert any("pinned was 1, now 0" in p for p in problems("UPDATE podcasts SET pinned = 0 WHERE id = 2"))
        assert any("queuePosition" in p for p in problems("UPDATE episodes SET queuePosition = NULL WHERE id = 'b1'"))
        assert any("is gone" in p for p in problems("DROP TABLE bookmarks"))
        assert any("columns gone" in p for p in problems("ALTER TABLE episodes DROP COLUMN positionMs"))
        assert any("unexpected rows" in p for p in problems("INSERT INTO playlists (id) VALUES ('extra')"))
        assert any("version is 12" in p for p in problems("PRAGMA user_version = 12"))
    print("Self-test passed: the comparison notices lost rows, changed values, lost tables and columns.")


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--old")
    parser.add_argument("--new")
    parser.add_argument("--version", type=int, help="the new build's database version")
    parser.add_argument("--out", type=Path, default=Path("upgrade-results"))
    parser.add_argument("--self-test", action="store_true")
    a = parser.parse_args()
    if a.self_test:
        self_test()
        return
    if not (a.old and a.new and a.version):
        parser.error("--old, --new and --version are needed")
    try:
        upgrade_test(a.old, a.new, a.version, a.out)
    except Failed as e:
        print(f"::error::Upgrade test failed: {str(e).splitlines()[0]}")
        sys.exit(f"\nFAILED: {e}")


if __name__ == "__main__":
    main()
