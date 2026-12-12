"""Index a small example or a reproducible mixture of two public text datasets."""
import argparse
import csv
import hashlib
import io
import itertools
import json
from pathlib import Path
import shutil
import tarfile
import time
import urllib.request

from client import Client, verify

ROOT = Path(__file__).resolve().parents[1]
ARCHIVES = {
    "stack.tar.gz": ("https://storage.googleapis.com/download.tensorflow.org/data/stack_overflow_16k.tar.gz",
                     "aace2b76a59fe70dc336d3524d33e52ce92314483ec01da1cd8d2a1c2a8126da"),
    "wiki.tgz": ("https://s3.amazonaws.com/fast-ai-nlp/dbpedia_csv.tgz",
                 "42db5221ddedddb673a4cabcc5f3a7d869714c878bcfe4ba94b29d14aa38e417"),
}


def archive(name):
    url, expected = ARCHIVES[name]
    path = ROOT / "data" / "downloads" / name
    path.parent.mkdir(exist_ok=True, parents=True)
    temp = path.with_suffix(".part")
    if not path.is_file():
        print(f"Downloading {name}", flush=True)
        with urllib.request.urlopen(url, timeout=90) as stream, temp.open("wb") as out:
            shutil.copyfileobj(stream, out)
    candidate = path if path.exists() else temp
    with candidate.open("rb") as stream:
        if hashlib.file_digest(stream, "sha256").hexdigest() != expected:
            raise ValueError(f"Checksum mismatch for {candidate}. Review the archive before retrying.")
    if candidate == temp:
        temp.replace(path)
    return path


def stack_posts(path):
    count = 0
    with tarfile.open(path, "r|gz") as tar:
        for entry in tar:
            if entry.isfile() and entry.name.endswith(".txt"):
                text = tar.extractfile(entry).read().decode("utf-8", "replace").strip().strip('"')
                count += 1
                yield {"id": "so:" + entry.name, "source": "stackoverflow",
                       "title": " ".join(text.split())[:100] or entry.name, "body": text[:95000]}
    if count != 16000:
        raise ValueError(f"Unexpected Stack Overflow count {count}")


def abstracts(path, count):
    # The training CSV is sorted by category. Take roughly equal numbers from all 14.
    remaining = [count // 14 + (i < count % 14) for i in range(14)]
    with tarfile.open(path, "r:gz") as tar:
        for entry in tar:
            if entry.name != "dbpedia_csv/train.csv":
                continue
            stream = io.TextIOWrapper(tar.extractfile(entry), encoding="utf-8", newline="")
            for row, (label, title, text) in enumerate(csv.reader(stream), 1):
                category = int(label) - 1
                if remaining[category]:
                    remaining[category] -= 1
                    yield {"id": f"wiki:{row}", "source": "dbpedia",
                           "title": title.strip() or f"Abstract {row}", "body": text}
            break
    if sum(remaining):
        raise ValueError("Missing DBpedia rows")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--count", type=int, help="100000 to 500000 documents. Omit for the small demo.")
    args = parser.parse_args()
    if args.count is None:
        items = iter(json.loads((ROOT / "examples" / "demo.json").read_text(encoding="utf-8")))
    else:
        if not 100000 <= args.count <= 500000:
            parser.error("Choose a total from 100000 to 500000")
        items = itertools.chain(stack_posts(archive("stack.tar.gz")),
                                abstracts(archive("wiki.tgz"), args.count - 16000))
    api = Client()
    started = time.perf_counter()
    total = 0
    while batch := list(itertools.islice(items, 1000)):
        response = api.request("/bulk", batch)
        if response["accepted"] != len(batch):
            raise RuntimeError("Incomplete batch")
        total += len(batch)
        if total % 10000 == 0:
            print(f"{total:,} acknowledged", flush=True)
    print(json.dumps({"loaded": total, "seconds": round(time.perf_counter() - started, 2),
                      **verify(args.count)}, indent=2))


if __name__ == "__main__":
    main()
