# 会话追踪上传与桌面端解密

## 1. 准备专用私有仓库

1. 在 GitHub 新建一个**专用私有仓库**（不要放项目代码），例如 `moread-traces`。
2. 至少创建一次初始提交（例如一个 `README.md`），并选定分支（默认 `main`）。
3. 把这个目录下的 `decrypt-trace.mjs` 复制到仓库的 `tools/decrypt-trace.mjs`，方便在电脑端解密。
4. 创建 **Fine-grained personal access token**，只授权该仓库的 **Contents: Read and write**。不要把 Token 写进仓库或聊天记录。

App 只会往仓库写 `traces/YYYY-MM-DD/<traceId>.enc`，文件名和提交信息不包含书名、会话标题或模型名。

## 2. 手机端

1. 打开「设置 → 关于 → API 调用日志 → 会话追踪」。
2. 打开「完整记录会话调用」。之后新的 AI 调用会按会话保存完整请求/响应；**开启前的旧会话无法补录**。
3. 在「GitHub 上传设置」填写 owner、repo、branch、路径前缀（默认 `traces`）和 Token，点「保存并测试」。
4. 先在「默认加密口令」设置一次口令（保存在本机加密存储）；之后回到会话列表，选择要分析的会话，点「上传到 GitHub」或「保存加密包」即可，不再每次输入。
   - 默认口令不会上传、不会写进追踪包或仓库；修改后旧密文仍需旧口令解密。
   - 单次上传也可临时选择「本次使用自定义口令」。
   - 上传前会再次检查仓库必须是私有的，并清洗疑似 API Key。

## 3. 电脑端解密

```bash
git clone git@github.com:<you>/<private-trace-repo>.git
cd <private-trace-repo>
node tools/decrypt-trace.mjs traces/2026-12-31/tr_xxx.enc
tar -xf tr_xxx.zip -C /tmp/moread-trace-tr_xxx
```

- Node 18+；脚本只使用内置 `crypto`。
- 使用手机端「默认加密口令」设置的同一个口令；也可以 `TRACE_PASSPHRASE=... node ...`，但更建议在终端交互输入，避免口令进入 shell 历史或 Claude Code 对话。
- 解压后用 Claude Code 打开 MoRead 项目，把 `/tmp/moread-trace-tr_xxx` 作为证据目录，按 `README.md` 的分析清单检查。

## 4. 包内容

- `manifest.json`：会话元数据、逐调用索引、usage 合计、缺失/截断/未完成标志。
  - `input` 口径因方言而异：OpenAI `prompt_tokens` 通常包含 cached 子集；Claude `input_tokens` 不含 cache read/creation。以原始 usage 为准。
- `summary.md`：逐调用表格。
- `calls/NNNN/request.json`：实际发送的完整请求体。
- `calls/NNNN/response.sse` 或 `response.json`：实际收到的响应。
- `calls/NNNN/meta.json`：状态、耗时、TTFT、finishReason、原始 usage。
- `messages.json`：消息索引（不含正文；正文在各次请求/响应里）。

## 5. 边界

- 只能看到 App 发出和收到的内容；中转平台在服务端追加的提示词、实际路由模型和计费口径不在包内。
- 中转不回传 usage 时，包内会标记 `usageMissing`，不要把它当成精确 token 数。
- 本地追踪明文保存在 App 私有目录；可在会话详情里删除，或在设置里关闭记录。
