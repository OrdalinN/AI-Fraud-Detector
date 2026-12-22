"""
Writes everything the Android app needs to run the website's full model on
the phone, so the app and the site give the same probability for the same
message:

    python scripts/build_android_model.py          # write
    python scripts/build_android_model.py --check  # fail if out of date (tests)

android/app/src/main/assets/
  ensemble_model.json  copy of browser-extension/ensemble_model.json
                       (scripts/export_extension_model.py)
  translit.json        tables and word lists of translit.py
  rules.json           word lists, brands and domains of fraud_logic.py
android/app/src/test/resources/
  rules_golden.json    what fraud_logic's code-SMS and warning checks say
                       about the texts of browser-extension/tests/
                       ensemble_golden.json and the two check files
                       (data/bank/code_sms_check.csv,
                       data/schemes/warnings_check.csv); RulesTest.kt must
                       agree on every one

Run it after scripts/export_extension_model.py and after any change in
fraud_logic.py or translit.py. The Kotlin code (EnsembleScorer.kt,
FraudRules.kt, Translit.kt) is a port of the logic; only the data comes
from here. The older, lighter model (char_model.tsv,
scripts/export_mobile_model.py) stays in the app as a fallback.
"""
from __future__ import annotations

import csv
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))
sys.path.insert(0, str(ROOT / "scripts"))
import fraud_logic as fl  # noqa: E402
import write_translit_js  # noqa: E402

EXT = ROOT / "browser-extension"
ASSETS = ROOT / "android" / "app" / "src" / "main" / "assets"
TEST_RES = ROOT / "android" / "app" / "src" / "test" / "resources"
MODEL_SRC = EXT / "ensemble_model.json"
GOLDEN_SRC = EXT / "tests" / "ensemble_golden.json"
CHECK_FILES = [ROOT / "data" / "bank" / "code_sms_check.csv", ROOT / "data" / "schemes" / "warnings_check.csv"]


def dumps(obj) -> str:
    return json.dumps(obj, ensure_ascii=False, separators=(",", ":")) + "\n"


def rules() -> dict:
    return {
        "urgent_words": fl.urgent_words, "secret_words": fl.secret_words, "money_words": fl.money_words,
        "loan_words": fl.loan_words, "vote_link_words": fl.vote_link_words, "threat_words": fl.threat_words,
        "identity_words": fl.identity_words, "reward_words": fl.reward_words,
        "pressure_phrases": fl.pressure_phrases, "verification_service_words": fl.verification_service_words,
        "suspicious_domain_words": fl.suspicious_domain_words, "suspicious_zones": fl.suspicious_zones,
        "known_brands": fl.KNOWN_BRANDS, "confusables": fl.CONFUSABLES,
        "official_sms_domains": fl.OFFICIAL_SMS_DOMAINS,
    }


def check_texts() -> list[str]:
    out = []
    for path in CHECK_FILES:
        with path.open(encoding="utf-8", newline="") as f:
            out += [row["text"] for row in csv.DictReader(f)]
    return out


def rules_golden() -> dict:
    texts = json.loads(GOLDEN_SRC.read_text(encoding="utf-8"))["texts"]
    extra = check_texts()
    return {
        "texts": len(texts),  # of ensemble_golden.json, the indexes below point into it
        "code": [i for i, t in enumerate(texts) if fl.is_code_notification(t)],
        "warning": [i for i, t in enumerate(texts) if fl.has_warning_language(t)],
        "extra": [[t, fl.is_code_notification(t), fl.has_warning_language(t)] for t in extra],
    }


def outputs() -> dict:
    return {
        ASSETS / "ensemble_model.json": MODEL_SRC.read_text(encoding="utf-8"),
        ASSETS / "translit.json": write_translit_js.tables_json() + "\n",
        ASSETS / "rules.json": dumps(rules()),
        TEST_RES / "rules_golden.json": dumps(rules_golden()),
    }


def main():
    check = "--check" in sys.argv[1:]
    stale = []
    for path, text in outputs().items():
        rel = path.relative_to(ROOT)
        if path.exists() and path.read_text(encoding="utf-8") == text:
            continue
        if check:
            stale.append(str(rel))
        else:
            path.write_text(text, encoding="utf-8")
            print(f"{rel}: written ({len(text.encode()) / 1e6:.2f} MB)")
    if stale:
        print("out of date: " + ", ".join(stale) + "\nrun: python scripts/build_android_model.py")
        return 1
    if check:
        print("Android model files are up to date")
    return 0


if __name__ == "__main__":
    sys.exit(main())
