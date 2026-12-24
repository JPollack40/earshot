#!/usr/bin/env python3
"""Upgrade test: an older Earshot's library must survive the update to the newest build.

Runs on an emulator in GitHub Actions (.github/workflows/emulator.yml). It does what a phone does: install
the older build, use it, then install the new release build over it. Two older builds are covered:

  --from 11  the published v1.0.0, which friends have
  --from 18  the first build with audiobooks (December 2026), with a book left partway at the top of the queue

  1. Install and open the older build, so the app itself creates its database.
  2. Fill that database with a MADE-UP library that uses every table and every column, open the older build
     again and check it shows the library.
  3. Install the new build over it and open it.
     Then close it as a person does, by swiping it away. Nothing was played, so every place must stay put.
  4. Check: no crash; the library shows on screen; the database is at the new version and passes SQLite's
     integrity check; every row and every value from before is unchanged; the download and settings are
     still there; and the safety copy taken before the upgrade is complete.

Both APKs must be signed with the same key and the emulator image must allow `adb root` (not a Play image).
The app's data is replaced, so it refuses to run on anything but an emulator.

  python3 upgrade_test.py --from 11 --old earshot-1.0.0.apk --new app-release.apk --version 18 --out results/
  python3 upgrade_test.py --self-test      # checks the comparison itself, no emulator needed
"""
import argparse
import re
import sqlite3
import subprocess
import sys
import time
import wave
import xml.etree.ElementTree as ET
from contextlib import closing
from pathlib import Path

PKG = "com.jpollack.earshot"
ACTIVITY = f"{PKG}/com.earshot.app.ui.MainActivity"
DATA = f"/data/data/{PKG}"
DB = f"{DATA}/databases/earshot.db"
SETTINGS = f"{DATA}/shared_prefs/settings.xml"
SAFETY = f"{DATA}/no_backup/library-safety"
OLD_BUILDS = {11: "v1.0.0", 18: "The audiobooks build"}  # database version -> what to call it
DOWNLOAD_NAME = "seed-download.mp3"
# The same file: as the app sees it, and where root can write it.
DOWNLOAD_APP_PATH = f"/storage/emulated/0/Android/data/{PKG}/files/episodes/{DOWNLOAD_NAME}"
BOOK_NAME = "seed-book-2.wav"
BOOK_APP_PATH = f"/storage/emulated/0/Android/data/{PKG}/files/{BOOK_NAME}"
BOOK_SECONDS = 600
MEDIA_DIR = f"/data/media/0/Android/data/{PKG}"
SEED_SETTINGS = {"speed": ("float", "1.5"), "ad_skip": ("string", "off")}


class Failed(Exception):
    pass


# ---- The made-up library ----

def made_up_library(now, version):
    """Table -> rows for a database of [version]. Each row names every column (checked by [fill])."""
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
    library = {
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
    if version >= 18:
        add_version_18(library, now, podcast, episode)
    return library


def add_version_18(library, now, podcast, episode):
    """What versions 12 to 18 added: new columns and tables, and an audiobook."""
    hour, day = 3_600_000, 86_400_000
    book = "content://com.android.externalstorage.documents/tree/primary%3AAudiobooks/document/primary%3AAudiobooks%2FMade-up"
    library["podcasts"].append(podcast(
        5, "The Made-up Book", feedUrl=f"earshot:book:{book}", description="Audiobook on this phone, 3 files",
        imageUrl=None, complete=1))
    for p in library["podcasts"]:
        p.update(serial=0, drip=0, smartSpeedStrength=None, feedEtag=None, feedLastModified=None,
                 finishThresholdMs=None, bookWhole=0)
    library["podcasts"][0].update(serial=1, drip=1, smartSpeedStrength="gentle", feedEtag='W/"abc"',
                                  feedLastModified="Mon, 21 Dec 2026 10:00:00 GMT", finishThresholdMs=90_000)
    library["podcasts"][-1].update(bookWhole=1)

    for e in library["episodes"]:
        if e["queuePosition"] is not None:
            e["queuePosition"] += 1  # the book goes first
    # Left 7 min 13 s into part 2, two days ago: reopening such a book backs up a whole minute, which must never
    # be saved unless it's played. It is opened once without its audio file and once with it.
    places = [dict(played=1, positionMs=0, lastPlayedAt=now - 3 * day),
              dict(positionMs=433_210, lastPlayedAt=now - 2 * day, queuePosition=0,
                   audioUrl=f"file://{BOOK_APP_PATH}"), dict()]
    for i, place in enumerate(places, start=1):
        library["episodes"].append(episode(
            f"book-{i:020d}", 5, f"Made-up Part {i}", **{
                "guid": f"{book}%2F{i}.wav", "audioUrl": f"{book}%2F{i}.wav", "mimeType": "audio/wav",
                "description": "", "pubDate": 0, "durationMs": BOOK_SECONDS * 1000, "feedDurationMs": 0,
                "episodeNo": float(i), **place}))
    for e in library["episodes"]:
        e.update(enclosureBytes=0, audioUpdatedAt=0, starred=0)
    library["episodes"][0].update(enclosureBytes=65_536, audioUpdatedAt=now - hour, starred=1)

    for t in library["transcripts"]:
        t["audioDurationMs"] = 1_800_123
    library["bookmarks"].append({
        **library["bookmarks"][0], "id": "bm3", "episodeId": f"book-{2:020d}", "feedUrl": f"earshot:book:{book}",
        "episodeTitle": "Made-up Part 2", "podcastTitle": "The Made-up Book", "imageUrl": None,
        "audioUrl": f"file://{BOOK_APP_PATH}", "positionMs": 400_000, "startMs": 400_000, "endMs": 400_000,
        "note": "A good line", "title": None})
    library["podcast_terms"] = [
        {"feedUrl": "https://feeds.example.invalid/1.xml", "termsJson": '["Aardvark","Robin Example"]',
         "fixesJson": '[{"from":"Ard Vark","to":"Aardvark"}]', "dirty": 1, "changedAt": now - hour}]
    library["jumps"] = [
        {"id": 1, "episodeId": "a1", "at": now - hour, "fromMs": 1_000, "toMs": 600_000, "cause": "seek", "device": "car"}]
    library["activity"] = [
        {"id": 1, "at": now - hour, "kind": "made_up", "text": "Something was tidied", "detail": "Aardvark Two",
         "episodeIds": '["a2"]', "undo": None, "undoneAt": 0}]


def tables(db):
    skip = ("android_metadata", "room_master_table")
    names = [r[0] for r in db.execute("SELECT name FROM sqlite_master WHERE type = 'table'")]
    return [n for n in names if n not in skip and not n.startswith("sqlite_")]


def columns(db, table):
    return [r[1] for r in db.execute(f"PRAGMA table_info(`{table}`)")]


def fill(path, library, expected):
    """Writes [library] into the database the older build made. Refuses to leave out a table or a column."""
    with closing(sqlite3.connect(path)) as db:
        db.execute("PRAGMA foreign_keys = ON")
        version = db.execute("PRAGMA user_version").fetchone()[0]
        if version != expected:
            raise Failed(f"The older build made a version {version} database; expected {expected}")
        if set(tables(db)) != set(library):
            raise Failed(f"The made-up library doesn't match the older build's tables: {set(tables(db)) ^ set(library)}")
        for table in library:  # podcasts come before episodes
            cols = columns(db, table)
            db.execute(f"DELETE FROM `{table}`")
            for row in library[table]:
                if set(row) != set(cols):
                    raise Failed(f"{table}: made-up row and the older build's columns differ: {set(row) ^ set(cols)}")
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


def swipe_away():
    """Removes the app from Recents, as a person closes it, so its closing saves run."""
    task = re.search(rf"taskId=(\d+): {re.escape(PKG)}/", shell("am stack list"))
    if not task:
        raise Failed("Earshot isn't among the recent apps, so it can't be swiped away")
    shell(f"am stack remove {task.group(1)}")
    time.sleep(5)
    if f" {PKG}/" in shell("am stack list"):
        raise Failed("Swiping Earshot away didn't close it")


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


def pull(remote, local):
    """Copies a file off the emulator. The connection sometimes drops halfway, which says nothing about the app."""
    for attempt in range(1, 4):
        try:
            run("adb", "pull", remote, str(local))
            return
        except Failed as e:
            if attempt == 3:
                raise
            print(f"Copying again (attempt {attempt} failed): {e}")
            time.sleep(5)
            run("adb", "wait-for-device")


def pull_db(remote, local):
    for suffix in ("", "-wal"):
        target = Path(str(local) + suffix)
        target.unlink(missing_ok=True)
        if shell(f"ls {remote}{suffix}", check=False).endswith(suffix or ".db"):
            pull(remote + suffix, target)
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
        pull(SETTINGS, local)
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
    pull(SETTINGS, local)
    return {e.get("name"): (e.tag, e.text if e.tag == "string" else e.get("value")) for e in ET.parse(local).getroot()}


def seed_download():
    """Not real audio on purpose: the new build must also cope with a queue head it can't play, without moving its place."""
    uid = shell(f"stat -c %u {DATA}")
    shell(f"mkdir -p {MEDIA_DIR}/files/episodes && head -c 65536 /dev/urandom > {MEDIA_DIR}/files/episodes/{DOWNLOAD_NAME}"
          f" && chown -R {uid}:ext_data_rw {MEDIA_DIR} && restorecon -R {MEDIA_DIR}")
    return shell(f"sha256sum {MEDIA_DIR}/files/episodes/{DOWNLOAD_NAME}").split()[0]


def push_library(seed):
    shell(f"rm -f {DB}-wal {DB}-shm {DB}-journal")
    push_as_app(seed, DB)


def seed_book_audio(work):
    """A real, quiet audio file for the book part at the top of the queue."""
    local = work / BOOK_NAME
    with wave.open(str(local), "wb") as w:
        w.setparams((1, 1, 8000, 0, "NONE", ""))
        w.writeframes(bytes([128, 132, 128, 124]) * (8000 * BOOK_SECONDS // 4))
    uid = shell(f"stat -c %u {DATA}")
    remote = f"{MEDIA_DIR}/files/{BOOK_NAME}"
    run("adb", "push", str(local), remote)
    shell(f"chown {uid}:ext_data_rw {remote} && chmod 660 {remote} && restorecon {remote}")
    local.unlink()


def open_and_swipe_away(which, titles, out, head_loads):
    """Opens the new build, lets it settle with nothing played, and closes it as a person does."""
    shell("logcat -c", check=False)
    open_app()
    wait_for_library(which, titles, out)
    time.sleep(10)  # start-up jobs (download cleanup and so on) get their chance to do harm
    check_no_crash(which)
    if head_loads and "Playback error" in run("adb", "logcat", "-d", "-s", "Earshot"):
        raise Failed("The made-up book didn't load, so its saved place wasn't really tested")
    swipe_away()
    close_app()


def upgrade_test(old_apk, new_apk, old_version, new_version, out):
    out.mkdir(parents=True, exist_ok=True)
    old = OLD_BUILDS[old_version]
    library = made_up_library(int(time.time() * 1000), old_version)
    titles = [r["title"] for t in ("podcasts", "episodes") for r in library[t] if not r["title"].startswith("Back")]
    prepare_device()

    step(f"Install the older build ({old}) and let it create its database")
    run("adb", "uninstall", PKG, check=False)
    run("adb", "install", "-g", old_apk)
    open_app()
    time.sleep(10)
    check_no_crash(f"{old} (empty)")
    close_app()

    step("Fill it with the made-up library and check the older build shows it")
    seed = out / "seed.db"
    pull_db(DB, seed)
    fill(seed, library, old_version)
    push_library(seed)
    seed_settings(out)
    download_hash = seed_download()
    has_book = old_version >= 18
    open_app()
    wait_for_library(old, titles, out)
    if has_book:
        time.sleep(10)
    close_app()
    before = out / "before.db"
    pull_db(DB, before)
    problems = compare(seed, before, old_version)
    if has_book:
        # The book's audio isn't there yet. This build then saves its place a minute early (fixed in PR 56);
        # seeing that here proves the same check on the new build would notice it. Then put the library back.
        if not any("positionMs was 433210, now 373210" in p for p in problems):
            raise Failed("The older build's known fault didn't show, so this test can't be trusted to notice it:\n  "
                         + "\n  ".join(problems))
        print("The older build's known fault, undone before the update:\n  " + "\n  ".join(problems))
        push_library(seed)
        pull_db(DB, before)
        problems = compare(seed, before, old_version)
    # If the older build changed the seed, the seed isn't a library it could have made: fix the seed.
    if problems:
        raise Failed("The older build changed the made-up library:\n  " + "\n  ".join(problems))

    step("Install the new build over it")
    run("adb", "install", "-r", "-g", new_apk)
    open_and_swipe_away("New build", titles, out, head_loads=False)

    step("Compare the library before and after")
    after = out / "after.db"
    pull_db(DB, after)
    problems = compare(before, after, new_version)

    step("Open and close the new build a second time, and compare again")
    if has_book:
        seed_book_audio(out)  # this time the book loads
    open_and_swipe_away("New build again", titles, out, head_loads=has_book)
    again = out / "after-again.db"
    pull_db(DB, again)
    problems += [f"second opening: {p}" for p in compare(before, again, new_version) if p not in problems]

    settings = read_settings(out)
    for name, expected in SEED_SETTINGS.items():
        if settings.get(name) != expected:
            problems.append(f"setting {name} was {expected}, now {settings.get(name)}")
    if download_hash not in shell(f"sha256sum {MEDIA_DIR}/files/episodes/{DOWNLOAD_NAME}", check=False):
        problems.append("the downloaded episode's file is gone or changed")

    copies = shell(f"ls {SAFETY}", check=False).split()
    copies = [c for c in copies if re.fullmatch(rf"earshot-v{old_version}-\d+-before-upgrade\.db", c)]
    if len(copies) == 1:
        copy = out / "safety-copy.db"
        pull_db(f"{SAFETY}/{copies[0]}", copy)
        problems += [f"safety copy: {p}" for p in compare(before, copy, old_version)]
    elif new_version > old_version or copies:  # no copy is taken when the database version stays the same
        problems.append(f"expected one safety copy from before the upgrade, found {copies}")

    if problems:
        raise Failed("The upgrade changed the library:\n  " + "\n  ".join(problems))
    counts = ", ".join(f"{len(rows)} {table}" for table, rows in library.items())
    print(f"\nPASSED: {old}, version {old_version} to {new_version}, nothing lost or changed ({counts}).")


# ---- Self-test: the comparison must notice damage ----

def self_test(old_version):
    import tempfile
    library = made_up_library(1_800_000_000_000, old_version)

    def make(path, damage=()):
        path.unlink(missing_ok=True)
        with closing(sqlite3.connect(path)) as db:
            for table, rows in library.items():
                key = "episodeId, kind" if table == "episode_ai" else next(iter(rows[0]))
                db.execute(f"CREATE TABLE {table} ({', '.join(rows[0])}, PRIMARY KEY ({key}))")
            db.execute(f"PRAGMA user_version = {old_version}")
            db.commit()
        fill(path, library, old_version)
        with closing(sqlite3.connect(path)) as db:
            for sql in damage:
                db.execute(sql)
            db.commit()
        return path

    with tempfile.TemporaryDirectory() as tmp:
        before = make(Path(tmp) / "before.db")

        def problems(*damage):
            return compare(before, make(Path(tmp) / "after.db", ("PRAGMA user_version = 99", *damage)), 99)

        assert problems() == [], problems()
        assert problems("ALTER TABLE podcasts ADD COLUMN brandNew INTEGER NOT NULL DEFAULT 0") == []
        assert any("rows lost" in p for p in problems("DELETE FROM episodes WHERE id = 'd1'"))
        assert any("pinned was 1, now 0" in p for p in problems("UPDATE podcasts SET pinned = 0 WHERE id = 2"))
        assert any("queuePosition" in p for p in problems("UPDATE episodes SET queuePosition = NULL WHERE id = 'b1'"))
        assert any("is gone" in p for p in problems("DROP TABLE bookmarks"))
        assert any("columns gone" in p for p in problems("ALTER TABLE episodes DROP COLUMN positionMs"))
        assert any("unexpected rows" in p for p in problems("INSERT INTO playlists (id) VALUES ('extra')"))
        assert any("version is 12" in p for p in problems("PRAGMA user_version = 12"))
    print(f"Self-test passed (from {old_version}): the comparison notices lost rows, changed values, lost tables and columns.")


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--from", dest="old_version", type=int, choices=OLD_BUILDS, default=11,
                        help="the older build's database version")
    parser.add_argument("--old")
    parser.add_argument("--new")
    parser.add_argument("--version", type=int, help="the new build's database version")
    parser.add_argument("--out", type=Path, default=Path("upgrade-results"))
    parser.add_argument("--self-test", action="store_true")
    a = parser.parse_args()
    if a.self_test:
        for version in OLD_BUILDS:
            self_test(version)
        return
    if not (a.old and a.new and a.version):
        parser.error("--old, --new and --version are needed")
    try:
        upgrade_test(a.old, a.new, a.old_version, a.version, a.out)
    except Failed as e:
        print(f"::error::Upgrade test failed: {str(e).splitlines()[0]}")
        sys.exit(f"\nFAILED: {e}")


if __name__ == "__main__":
    main()
