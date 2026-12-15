#!/usr/bin/env python3
"""Build the short recorded pronunciation samples. Requires curl and ffmpeg."""

from concurrent.futures import ThreadPoolExecutor
from hashlib import md5
from pathlib import Path
from subprocess import run
from tempfile import TemporaryDirectory
from urllib.parse import quote

ROOT = Path(__file__).resolve().parents[2]
OUTPUT = ROOT / "app/src/main/assets/pronunciation-phones"
CC0_COMMIT = "81c8086257d84f5e434790603bb39b901df8143c"
# Ruben Schachtenhaufen, NewDanishPhonetics/IPA-sound-files, CC0.
CC0 = "a æ ɑ b d e ɛ f ɡ h i j k l m n ŋ o ɔ p r s ʃ t θ ð u v w z ʒ ʌ ɾ ʔ".split()
# Commons filename, credit, preferred license. URLs are also given to APK users.
COMMONS = {
    "ɪ": ("Near-close_near-front_unrounded_vowel.ogg", "Denelson83", "CC BY-SA 3.0"),
    "ʊ": ("Near-close_near-back_rounded_vowel.ogg", "Denelson83", "CC BY-SA 3.0"),
    "ə": ("Mid-central_vowel.ogg", "Denelson83", "CC BY-SA 3.0"),
    "ɚ": ("Regular_and_r-colored_vowels.ogg", "Denelson83", "CC BY-SA 3.0"),
    "ɹ": ("Alveolar_approximant.ogg", "Erutuon", "CC BY-SA 3.0"),
    "tʃ": ("Voiceless_palato-alveolar_affricate.ogg", "Peter Isotalo", "CC BY-SA 3.0"),
    "dʒ": ("Voiced_palato-alveolar_affricate.ogg", "Octane", "public domain"),
    "aɪ": ("En-us-I.ogg", "English (GenAm) on Wikimedia Commons", "public domain"),
    "eɪ": ("En-us-A.ogg", "English (GenAm) on Wikimedia Commons", "public domain"),
    "oʊ": ("En-us-O.ogg", "DroEsperanto", "public domain"),
    "aʊ": ("En-us-ow.ogg", "Dvortygirl", "CC BY-SA 3.0"),
    "ɔɪ": ("En-us-toy.ogg", "Dvortygirl", "public domain"),
}


def build(clips: Path):
    def pull(symbol):
        key = "_".join(format(ord(c), "x") for c in symbol)
        args = []
        if symbol in COMMONS:
            name, _, _ = COMMONS[symbol]
            digest = md5(name.encode("utf-8"), usedforsecurity=False).hexdigest()
            url = f"https://upload.wikimedia.org/wikipedia/commons/{digest[0]}/{digest[:2]}/{quote(name)}"
            if symbol == "ɚ":
                # The source says plain schwa first, then its rhoticized counterpart.
                args = ["-ss", "0.85"]
            elif symbol == "ɔɪ":
                # Voicing starts at ~126 ms after the /t/ burst and aspiration.
                args = ["-ss", "0.124", "-t", "0.25", "-af", "afade=t=in:d=0.010,afade=t=out:st=0.22:d=0.03"]
        else:
            name = f"{'g' if symbol == 'ɡ' else symbol}.wav"
            url = f"https://raw.githubusercontent.com/NewDanishPhonetics/IPA-sound-files/{CC0_COMMIT}/{quote(name)}"
        src = clips / name
        run(["curl", "-fSsL", "--retry", "1", "--max-time", "35", "-o", str(src), url], check=True)
        run(["ffmpeg", "-hide_banner", "-loglevel", "error", "-y", "-i", str(src), *args,
             "-map_metadata", "-1", "-ac", "1", "-ar", "24000", "-c:a", "libvorbis", "-q:a", "4",
             str(OUTPUT / (key + ".ogg"))], check=True)

    with ThreadPoolExecutor(max_workers=8) as pool:
        list(pool.map(pull, CC0 + list(COMMONS)))


if __name__ == "__main__":
    OUTPUT.mkdir(parents=True, exist_ok=True)
    with TemporaryDirectory() as clips:
        build(Path(clips))
    lines = [
        "Replay recorded phoneme examples / 音素示范录音",
        "",
        "All clips are human recordings. Some consonants include a short carrier vowel.",
        "Files are re-encoded in mono Vorbis. The rhotic schwa and /ɔɪ/ are excerpts;",
        "the latter omits the /t/ from 'toy' and has short fades.",
        "",
        "CC0 1.0 — Ruben Schachtenhaufen, IPA-sound-files (sounds: " + ", ".join(CC0) + ")",
        "https://creativecommons.org/publicdomain/zero/1.0/",
        f"https://github.com/NewDanishPhonetics/IPA-sound-files/tree/{CC0_COMMIT}",
        "",
        "CC BY-SA 3.0 — https://creativecommons.org/licenses/by-sa/3.0/",
    ]
    for symbol, (name, author, license_name) in COMMONS.items():
        lines += [f"/{symbol}/ — {author}, {license_name}", f"https://commons.wikimedia.org/wiki/File:{quote(name)}"]
    (OUTPUT / "CREDITS.txt").write_text("\n".join(lines) + "\n", encoding="utf-8")
