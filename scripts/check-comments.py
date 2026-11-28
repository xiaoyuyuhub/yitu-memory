#!/usr/bin/env python3
"""统计生产 Java/TypeScript/单文件组件中的中文说明性注释。"""
from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parents[1]
HAN = re.compile(r"[\u3400-\u9fff]")
STRUCTURAL = re.compile(r"[(){}\[\];,.\s]+")


def measure(source: Path) -> tuple[int, int]:
    """逐行分类。代码行尾注释仍算代码，纯注释定界符不计为内容。"""
    comments = code = 0
    terminator = None
    for raw in source.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line:
            continue
        if terminator is not None:
            prose, separator, remainder = line.partition(terminator)
            comments += bool(HAN.search(prose))
            if separator:
                terminator = None
                code += bool(remainder.strip())
            continue
        if line.startswith(("//", "/*", "<!--")):
            if not line.startswith("//"):
                marker = "-->" if line.startswith("<!--") else "*/"
                line, separator, remainder = line[2:].partition(marker)
                if not separator:
                    terminator = marker
                code += bool(remainder.strip())
            comments += bool(HAN.search(line))
        elif not STRUCTURAL.fullmatch(line):
            code += 1
    return comments, code


def summarize(label: str, paths: list[Path]) -> bool:
    """同时按模块和整体输出结果，便于定位缺少设计说明的层。"""
    rows = [measure(path) for path in paths]
    comments = sum(row[0] for row in rows)
    code = sum(row[1] for row in rows)
    percentage = 100 * comments / (comments + code)
    print(f"{label}: {comments}/{comments + code} = {percentage:.2f}%")
    return comments > code


java = sorted((ROOT / "backend/src/main/java").rglob("*.java"))
web_root = ROOT / "frontend/src"
typescript = sorted(web_root.rglob("*.ts"))
vue = sorted(web_root.rglob("*.vue"))
checks = [summarize("Java", java), summarize("TypeScript", typescript),
          summarize("Vue", vue), summarize("全部生产源码", java + typescript + vue)]
sys.exit(0 if all(checks) else 1)
