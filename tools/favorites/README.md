# 官方导出对话导入云端收藏

把官方版 MoRead 导出的 Markdown 对话转换成云端收藏快照，写入私有 GitHub 仓库的
`<根目录>/favorites/`，App 的「收藏」页即可浏览。

> 官方导出只有文字记录：没有原始消息结构、工具卡片、图片文件和互动界面。
> 导入的收藏会标记为「官方导出 · 仅文字」，这些缺失项无法还原。

## 用法

```bash
# 先看会生成什么（不写文件、不上传）
python tools/favorites/import_official_exports.py 导出的目录 --dry-run

# 只写本地目录（符合仓库布局）
python tools/favorites/import_official_exports.py 导出的目录 --out ./favorites-out

# 直接上传到私有仓库（需要 Contents 读写 Token）
python tools/favorites/import_official_exports.py 导出的目录 \
  --repo owner/repo --branch main --root moread \
  --token "$FAVORITES_GITHUB_TOKEN"
```

Token 也可以放在环境变量 `FAVORITES_GITHUB_TOKEN` 或 `GITHUB_TOKEN`。不要在命令行历史里
留下 Token 时，优先使用环境变量。

## 参数

- `--book "书名"` / `--persona "伴读名"`：覆盖从导出文件里推断的结果（仅单个文件时有效）。
- `--root moread`：仓库数据根目录；收藏写入 `<root>/favorites/books/<bookKey>/<favoriteId>/`
  或 `<root>/favorites/library/<favoriteId>/`。
- `--dry-run`：只打印目标路径和摘要。
- `--out DIR`：只写本地，不上传。
- `--repo owner/repo --branch main`：上传到 GitHub；先传 `conversation.json`，最后传
  `meta.json`，中途失败不会在 App 列表里露出残缺收藏。

同一个文件重跑会得到相同的 `favoriteId`（`md-` + 文件内容 SHA-256 前 16 位），覆盖更新而不是
重复收藏。解析失败会报告文件名并跳过，不会静默生成错误对话。

## 测试

```bash
cd tools/favorites
python -m unittest test_import_official_exports.py
```
