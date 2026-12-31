# ReachAI Model Service

`reachai-model-service` 负责官方模型目录同步、提供商账号、模型实例（含输入/输出单价元数据）以及统一签名的 Chat（含逐块流式与 OpenAI Vision `image_url` 多模态透传）、Embedding、Rerank、OCR、TTS 和 ASR 网关调用。只读写自有表；跨服务通过带请求体签名与防重放 Nonce 的显式内部 API 协作，同库不改变所有权。

- 源码：`src/main/java/`，配置：`src/main/resources/application.yml`。
- 公共请求、身份和调用方向见[架构](../../docs/architecture.md)与[公共路由](../../docs/contracts/public-routes.md)。
- 精确表归属见[所有权清单](../../docs/contracts/tables.md)，服务间调用见[内部 API](../../docs/contracts/internal-apis.md)。

在仓库根目录运行相关模块测试：

```powershell
mvn -pl :reachai-model-service -am test
```

本地构建/启动见[开发](../../docs/development.md)，正式环境配置与验收见[运维](../../docs/operations.md)。模块源码、配置和实际运行结果决定当前行为，本页不复制另一份端口、字段或部署状态表。

## 媒体服务协议

模型实例类型区分任务，协议决定调用形式。路径相对账号的 Base URL，可在连接中用 `mediaPath` 指定。使用同一套认证和出站地址校验，不跟随重定向。单文件上限 8 MiB。

| 任务 | OPENAI_COMPATIBLE | MEDIA_JSON |
| --- | --- | --- |
| OCR | `/chat/completions`，单图对话读取文字 | `/ocr`，图片或 PDF，结果为 `text` 和可选的 `pages`、`blocks` |
| ASR | `/audio/transcriptions`，multipart 文件 | `/asr`，音频，结果为 `text` 和可选的 `duration`、`segments` |
| TTS | `/audio/speech`，返回 MP3 或 WAV 字节 | `/tts`，结果的 `data` 为对应格式音频的 Base64 |

使用通义千问的百炼工作空间兼容地址和默认路径时，以下型号自动使用同一工作空间的原生接口。Token Plan、私有协议和自定义路径沿用各自配置。

- [qwen3-tts-flash](https://help.aliyun.com/zh/model-studio/qwen-tts-api) 从 SSE 读取 PCM，封装为 24 kHz 单声道 WAV。仅支持默认语速。服务不访问响应里的音频下载链接。
- [qwen-audio-3.0-asr-flash](https://help.aliyun.com/zh/model-studio/qwen-audio-asr-http-api) 使用音频 Data URI 和可选语言提示，读取转写文本和时长。
- [qwen3.7-text-rerank](https://help.aliyun.com/zh/model-studio/text-rerank-api) 使用原生重排接口，按上游结果顺序返回文档索引和分数。

私有协议发送 JSON POST，包含 `model` 和大写 `operation`。OCR 和 ASR 发送 `data`（纯 Base64）、`mimeType` 及可选 `language`。TTS 发送 `text`、`voice`、`format` 与 `speed`。图片支持 PNG、JPEG、WebP，音频输入支持 WAV、MP3、MP4、OGG、WebM 和 FLAC。

`defaultOptions.reachai` 中的能力覆盖、价格、向量空间与语音参数由网关消费。备选模型须保留请求需要的能力，向量服务跨模型切换需声明相同的空间。未定价或缺失 Token 用量时不估算费用。用量口径见[管理说明](../../docs/developer/model-setup.md#用量与限额)。
