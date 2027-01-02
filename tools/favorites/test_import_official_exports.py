import tempfile
import unittest
from pathlib import Path

from import_official_exports import book_key_for_title, parse_export


BOOK_EXPORT = """# 测试对话

> 《示例书》 · 与 小伴 的伴读对话
> 由墨知 MoRead 导出 · 2026-01-01 12:00

---

**我** · 2026-01-01 12:00

你好

---

**小伴** · 2026-01-01 12:01

> **思考过程**
>
> 先回忆。

第一章讲了主人公出发。

---

**我** · 2026-01-01 12:02

谢谢
"""

LIBRARY_EXPORT = """# 书库话题

> 书库伴读 · 与 阿书 的对话
> 由墨知 MoRead 导出 · 2026-01-01 12:00

---

**我** · 2026-01-01 12:00

最近读什么？

---

**阿书** · 2026-01-01 12:01

可以聊聊那本。

---
"""


class ImportOfficialExportsTest(unittest.TestCase):
    def parse(self, text: str):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "chat.md"
            path.write_text(text, encoding="utf-8")
            return parse_export(path, None, None)

    def test_book_export(self):
        result = self.parse(BOOK_EXPORT)
        meta, snapshot = result["meta"], result["snapshot"]
        self.assertEqual(meta["conversationType"], "COMPANION")
        self.assertEqual(meta["book"]["title"], "示例书")
        self.assertEqual(meta["book"]["bookKey"], book_key_for_title("示例书"))
        self.assertEqual(meta["personaName"], "小伴")
        self.assertEqual(meta["messageCount"], 3)
        self.assertEqual(meta["source"], "official-markdown")
        self.assertFalse(meta["complete"])
        self.assertEqual([m["role"] for m in snapshot["messages"]], ["user", "assistant", "user"])
        self.assertIn("思考过程", snapshot["messages"][1]["content"])

    def test_library_export_and_idempotent_id(self):
        first = self.parse(LIBRARY_EXPORT)
        second = self.parse(LIBRARY_EXPORT)
        self.assertEqual(first["meta"]["conversationType"], "LIBRARY_COMPANION")
        self.assertIsNone(first["meta"]["book"])
        self.assertEqual(first["meta"]["favoriteId"], second["meta"]["favoriteId"])
        self.assertTrue(first["meta"]["favoriteId"].startswith("md-"))
        self.assertEqual(len(first["snapshot"]["messages"]), 2)

    def test_invalid_export_is_rejected(self):
        with self.assertRaises(ValueError):
            self.parse("没有标题也没有发言\n")


if __name__ == "__main__":
    unittest.main()
