#!/usr/bin/env python3
"""把官方版 MoRead 导出的 Markdown 对话转换成云端收藏快照并上传。

只使用 Python 3 标准库。官方导出只有文字记录，转换后的收藏会标记为
official-markdown / lossy，App 查看时会提示「仅文字」。
"""

from __future__ import annotations

import argparse
import base64
import hashlib
import json
import os
import re
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

USER_NAMES = {"我", "用户", "user", "me"}
HEADER_RE = re.compile(r"^\*\*(.+?)\*\*\s*·\s*(\d{4}-\d{2}-\d{2} \d{2}:\d{2})\s*$")
BOOK_SUBTITLE_RE = re.compile(r"^《(.+?)》\s*·\s*与\s*(.+?)\s*的伴读对话\s*$")
LIBRARY_SUBTITLE_RE = re.compile(r"^书库伴读\s*·\s*与\s*(.+?)\s*的对话\s*$")
SPEAKER_SPLIT_RE = re.compile(
    r"\n---\s*\n(?=\*\*[^\n]+\*\*\s*·\s*\d{4}-\d{2}-\d{2} \d{2}:\d{2})"
)
MISSING = ["tool-cards", "images", "genui", "per-message-boundaries"]


def normalize_title(title: str) -> str:
    return re.sub(r"\s+", " ", title.strip()).lower()


def book_key_for_title(title: str) -> str:
    normalized = normalize_title(title)
    slug = re.sub(r"[^\w]+", "-", normalized.lower()).replace("_", "-").strip("-")[:48] or "book"
    digest = hashlib.sha256(normalized.encode("utf-8")).hexdigest()[:8]
    return f"{slug}-{digest}"


def parse_millis(value: str) -> int:
    # 官方导出写的是导出设备的本地时间；脚本运行在同一台电脑时按本地时区解释。
    try:
        return int(time.mktime(time.strptime(value, "%Y-%m-%d %H:%M")) * 1000)
    except ValueError as error:
        raise ValueError(f"无法解析时间：{value}") from error


def parse_export(path: Path, book_override: str | None, persona_override: str | None) -> dict:
    raw = path.read_bytes()
    text = raw.decode("utf-8-sig")
    lines = text.splitlines()

    title = ""
    subtitle_lines: list[str] = []
    body_start = 0
    for index, line in enumerate(lines):
        stripped = line.strip()
        if not title and stripped.startswith("# "):
            title = stripped[2:].strip()
            continue
        if stripped.startswith(">"):
            subtitle_lines.append(stripped[1:].strip())
            continue
        if stripped == "---" and title:
            body_start = index
            break
    if not title:
        raise ValueError("缺少 `# 标题`")

    book_title = book_override
    persona = persona_override
    for line in subtitle_lines:
        match = BOOK_SUBTITLE_RE.match(line)
        if match:
            book_title = book_title or match.group(1).strip()
            persona = persona or match.group(2).strip()
            continue
        match = LIBRARY_SUBTITLE_RE.match(line)
        if match:
            persona = persona or match.group(1).strip()

    body = "\n".join(lines[body_start:])
    if body.lstrip().startswith("---"):
        body = body.lstrip()[3:]
    blocks = [block for block in SPEAKER_SPLIT_RE.split(body) if block.strip()]

    messages = []
    for block in blocks:
        block = block.strip("\n")
        if not block.strip():
            continue
        block_lines = block.splitlines()
        header = block_lines[0].strip()
        match = HEADER_RE.match(header)
        if not match:
            raise ValueError(f"无法识别发言块标题：{header[:80]}")
        speaker = match.group(1).strip()
        created_at = parse_millis(match.group(2).strip())
        content = "\n".join(block_lines[1:]).strip("\n")
        role = "user" if speaker in USER_NAMES else "assistant"
        messages.append(
            {
                "role": role,
                "content": content,
                "createdAt": created_at,
                "editedAt": None,
                "reasoningContent": None,
                "toolCallsJson": None,
                "toolCallId": None,
                "attachments": [],
                "uiStateJson": None,
                "uiContextJson": None,
                "clientRoundId": None,
                "sourceBookIdsJson": None,
                "tokenUsage": None,
                "inputTokens": None,
                "outputTokens": None,
                "generationTimeMs": None,
                "relatedRoundIdsJson": None,
                "sourceScopeChapterIndex": -1,
                "sourceScopeCharOffset": -1,
            }
        )
    if not messages:
        raise ValueError("没有识别到任何发言块")

    persona = (persona or "伴读").strip() or "伴读"
    favorite_id = "md-" + hashlib.sha256(raw).hexdigest()[:16]
    created_at = messages[0]["createdAt"]
    updated_at = messages[-1]["createdAt"]
    book = None
    if book_title and book_title.strip():
        book_title = book_title.strip()
        book = {
            "bookKey": book_key_for_title(book_title),
            "title": book_title,
            "author": "",
            "sourceSha256": None,
            "sourceRevision": None,
            "sourceType": None,
            "sourceByteSize": None,
            "coverAsset": None,
        }
    conversation_type = "COMPANION" if book else "LIBRARY_COMPANION"
    snapshot = {
        "schema": 1,
        "conversation": {
            "title": title,
            "type": conversation_type,
            "book": book,
            "persona": {"name": persona, "avatarAsset": None, "appearanceJson": None},
            "bookScopes": [],
            "createdAt": created_at,
            "updatedAt": updated_at,
        },
        "messages": messages,
        "assets": [],
        "missingAssets": [],
    }
    meta = {
        "schema": 1,
        "favoriteId": favorite_id,
        "title": title,
        "conversationType": conversation_type,
        "book": book,
        "personaName": persona,
        "createdAt": created_at,
        "updatedAt": updated_at,
        "sourceUpdatedAt": updated_at,
        "messageCount": sum(1 for m in messages if m["role"] in ("user", "assistant")),
        "assetCount": 0,
        "source": "official-markdown",
        "complete": False,
        "missing": MISSING,
    }
    return {"meta": meta, "snapshot": snapshot}


def target_dir(meta: dict, root: str) -> str:
    root = root.strip("/")
    favorite_id = meta["favoriteId"]
    book = meta.get("book")
    if book and book.get("bookKey"):
        return f"{root}/favorites/books/{book['bookKey']}/{favorite_id}"
    return f"{root}/favorites/library/{favorite_id}"


def write_local(base: Path, meta: dict, snapshot: dict, root: str) -> Path:
    relative = target_dir(meta, root)
    directory = base / relative
    directory.mkdir(parents=True, exist_ok=True)
    (directory / "conversation.json").write_text(
        json.dumps(snapshot, ensure_ascii=False, indent=2), encoding="utf-8"
    )
    (directory / "meta.json").write_text(
        json.dumps(meta, ensure_ascii=False, indent=2), encoding="utf-8"
    )
    return directory


def github_request(method: str, url: str, token: str, payload: dict | None = None) -> tuple[int, dict]:
    data = json.dumps(payload).encode("utf-8") if payload is not None else None
    request = urllib.request.Request(url, data=data, method=method)
    request.add_header("Authorization", f"Bearer {token}")
    request.add_header("Accept", "application/vnd.github+json")
    request.add_header("X-GitHub-Api-Version", "2022-11-28")
    request.add_header("User-Agent", "MoRead-favorites-import")
    if data is not None:
        request.add_header("Content-Type", "application/json; charset=utf-8")
    try:
        with urllib.request.urlopen(request, timeout=120) as response:
            body = response.read().decode("utf-8")
            return response.status, json.loads(body) if body else {}
    except urllib.error.HTTPError as error:
        body = error.read().decode("utf-8", "replace")
        try:
            message = json.loads(body).get("message", body[:200])
        except json.JSONDecodeError:
            message = body[:200]
        raise RuntimeError(f"GitHub {method} {url} 返回 {error.code}：{message}") from error


def upload_file(repo: str, branch: str, path: str, data: bytes, token: str, message: str) -> str:
    encoded_path = "/".join(urllib.parse.quote(part, safe="") for part in path.split("/"))
    base = f"https://api.github.com/repos/{repo}/contents/{encoded_path}"
    existing_sha = None
    try:
        _, info = github_request("GET", f"{base}?ref={urllib.parse.quote(branch, safe='')}", token)
        existing_sha = info.get("sha")
    except RuntimeError as error:
        if "返回 404" not in str(error):
            raise
    payload = {
        "message": message,
        "content": base64.b64encode(data).decode("ascii"),
        "branch": branch,
    }
    if existing_sha:
        payload["sha"] = existing_sha
    _, result = github_request("PUT", base, token, payload)
    return result.get("content", {}).get("sha", "")


def ensure_private_repo(repo: str, token: str) -> None:
    _, info = github_request("GET", f"https://api.github.com/repos/{repo}", token)
    if not info.get("private"):
        raise RuntimeError("目标仓库不是私有仓库，已拒绝上传")


def upload(repo: str, branch: str, token: str, root: str, meta: dict, snapshot: dict) -> None:
    directory = target_dir(meta, root)
    # 先传快照，最后传 meta：中途失败不会让列表里出现残缺收藏。
    upload_file(
        repo,
        branch,
        f"{directory}/conversation.json",
        json.dumps(snapshot, ensure_ascii=False, indent=2).encode("utf-8"),
        token,
        f"Save favorite conversation {meta['favoriteId'][-8:]}",
    )
    upload_file(
        repo,
        branch,
        f"{directory}/meta.json",
        json.dumps(meta, ensure_ascii=False, indent=2).encode("utf-8"),
        token,
        f"Save favorite {meta['title'][:40]}",
    )


def collect_files(paths: list[str]) -> list[Path]:
    files: list[Path] = []
    for raw in paths:
        path = Path(raw)
        if path.is_dir():
            files.extend(sorted(path.rglob("*.md")))
        else:
            files.append(path)
    return files


def main() -> int:
    parser = argparse.ArgumentParser(description="把官方版 MoRead 导出的 Markdown 对话导入云端收藏")
    parser.add_argument("paths", nargs="+", help="官方导出的 .md 文件或目录")
    parser.add_argument("--book", help="覆盖推断出的书名（仅单个文件时有效）")
    parser.add_argument("--persona", help="覆盖推断出的伴读名（仅单个文件时有效）")
    parser.add_argument("--root", default="moread", help="仓库数据根目录（默认 moread）")
    parser.add_argument("--out", help="只写入本地目录，不上传")
    parser.add_argument("--repo", help="GitHub owner/repo；提供后上传")
    parser.add_argument("--branch", default="main", help="目标分支（默认 main）")
    parser.add_argument("--token", help="GitHub Token；也可用 FAVORITES_GITHUB_TOKEN 或 GITHUB_TOKEN")
    parser.add_argument("--dry-run", action="store_true", help="只打印将写入的路径和摘要")
    args = parser.parse_args()

    if not args.dry_run and not args.out and not args.repo:
        parser.error("请指定 --dry-run、--out DIR 或 --repo owner/repo")
    if args.repo and "/" not in args.repo:
        parser.error("--repo 格式应为 owner/repo")
    token = args.token or os.environ.get("FAVORITES_GITHUB_TOKEN") or os.environ.get("GITHUB_TOKEN")
    if args.repo and not token:
        parser.error("上传需要 --token 或 FAVORITES_GITHUB_TOKEN / GITHUB_TOKEN")

    files = collect_files(args.paths)
    if not files:
        parser.error("没有找到 .md 文件")
    if args.repo:
        try:
            ensure_private_repo(args.repo, token or "")
        except Exception as error:  # noqa: BLE001
            print(f"[失败] {error}", file=sys.stderr)
            return 1
    failures = 0
    for path in files:
        if not path.is_file():
            print(f"[跳过] 文件不存在：{path}", file=sys.stderr)
            failures += 1
            continue
        try:
            result = parse_export(path, args.book, args.persona)
        except Exception as error:  # noqa: BLE001 - 给用户逐文件报告
            print(f"[失败] {path}：{error}", file=sys.stderr)
            failures += 1
            continue
        meta, snapshot = result["meta"], result["snapshot"]
        relative = target_dir(meta, args.root)
        print(
            f"[解析] {path.name} → {relative} | {meta['messageCount']} 条 | "
            f"书籍：{meta['book']['title'] if meta.get('book') else '书库'} | 伴读：{meta['personaName']}"
        )
        if args.dry_run:
            continue
        try:
            if args.out:
                directory = write_local(Path(args.out), meta, snapshot, args.root)
                print(f"  [已写入] {directory}")
            if args.repo:
                upload(args.repo, args.branch, token or "", args.root, meta, snapshot)
                print("  [已上传]")
        except Exception as error:  # noqa: BLE001
            print(f"[失败] {path}：{error}", file=sys.stderr)
            failures += 1
    if failures:
        print(f"完成，但有 {failures} 个文件失败。", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
