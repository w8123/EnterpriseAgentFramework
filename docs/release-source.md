# 源码发布与验签

从 [GitHub Releases](https://github.com/w8123/EnterpriseAgentFramework/releases) 下载同一版本的四个附件。以 `v0.1.0` 为例，这份证明记录的是从已发布标签重新归档源码的过程。原镜像构建时间、内容和标签保持不变。

| 文件后缀 | 用途 |
| --- | --- |
| `-source.tar.gz` | 从指定 Git 提交导出的源文件 |
| `-source.tar.gz.sigstore.json` | 对压缩包字节的签名、短期证书与验证材料 |
| `-source.tar.gz.provenance.sigstore.json` | 包含签名及验证材料的 SLSA 来源证明 |
| `-source.tar.gz.intoto.jsonl` | 取自上一文件的单行 in-toto DSSE 信封，供其他工具读取 |

GitHub 自动生成的 Source code 下载项、平台镜像和各 SDK 是独立制品。这里的签名只覆盖表中指定的源码包。签名核对的是来源和完整性，历史版本仍应按[安全政策](../SECURITY.md)评估升级需求。

## 使用者验证

在可信的 `main` 检出目录中准备 Git、Python 3.11+ 和 [Cosign 3](https://docs.sigstore.dev/cosign/system_config/installation/)。从[发布工作流](https://github.com/w8123/EnterpriseAgentFramework/actions/workflows/release-source.yml)找到该标签对应的成功运行，审阅并取得工作流所在的完整提交号。另行核对发布标签对应的源码提交号。不要直接接受附件自报的签名者或修订号。

```sh
tag=v0.1.0
source_commit=6a8d156ef18661b4b5e13d91bbfdc459b222a0a8
git fetch origin main --tags
git rev-parse "refs/tags/$tag^{commit}"
# 也可以从网页下载四个附件到空目录 release-assets/
gh release download "$tag" -R w8123/EnterpriseAgentFramework -p "reachai-$tag-source.tar.gz*" -D release-assets
python3 scripts/release_source.py verify "$tag" "$source_commit" "$signer_commit"
```

运行前将 `signer_commit` 设置为刚核对的工作流提交号。脚本要求完整历史，并检查标签指向、祖先关系、两份签名、文件名、SHA-256、构建参数、源码和工作流的修订号及独立信封。只有命令返回零并显示 `Verified` 与对应的运行链接后才使用附件。失败时保留文件和错误信息，核对标签、签名工作流及下载来源。不要跳过证书、透明日志或摘要校验。

Cosign 通过 [Sigstore 的 TUF 信任根](https://docs.sigstore.dev/cosign/system_config/custom_components/) 获取并校验 Fulcio 与透明日志的公钥，用受信证书中的临时公钥验签。发布过程没有需要分发的长期私钥。证书身份必须是 `https://github.com/w8123/EnterpriseAgentFramework/.github/workflows/release-source.yml@refs/heads/main`，签发身份来自 `https://token.actions.githubusercontent.com`。只校验发布方名称或只看 JSON 文件不足以证明来源。

## 维护者操作

1. 确认公开的稳定版 Release 已存在。核对其 `v主.次.补丁` 标签及完整提交号。使用 `git rev-parse 'refs/tags/v0.1.0^{commit}'` 解析附注标签，避免误用标签对象的 ID。
2. 在开源库 `main` 手动运行 [Sign release source](../.github/workflows/release-source.yml)，填入 `tag` 和 `commit`。工作流只读仓库，仅签名任务可申请短期 OIDC 身份。流程不会改标签、构建镜像或写入 Release。
3. 在受信设备从该次成功运行下载 `source-标签-尝试序号` 产物至空目录 `release-assets/`，按上节独立验签。复核远端标签仍指向原提交且不存在同名附件，再使用具有发布权限的账号上传。遇到重名或上传中断时先比对远端摘要，保留已有文件。

```sh
base="release-assets/reachai-$tag-source.tar.gz"
gh release upload "$tag" -R w8123/EnterpriseAgentFramework \
  "$base" "$base.sigstore.json" "$base.provenance.sigstore.json" "$base.intoto.jsonl"
```

4. 重新下载公开附件到新的空目录，重复使用者验证。源码归档与镜像分开核对。镜像按 [images 工作流](../.github/workflows/images.yml) 中的独立构建证明和发布说明中的镜像摘要验证。

## Build v1

构建类型 URI 为本节在公开主分支的链接。`externalParameters` 只有稳定标签 `tag` 和审阅过的 `commit`。`resolvedDependencies` 分别标识源码标签和执行打包脚本的 `main` 提交。`runDetails` 记录工作流身份及运行尝试链接。

GitHub 托管的 Linux 运行器检出完整历史。`git archive` 读取目标提交的 Git 树，使用 LF、`tar.umask=0002` 和 `reachai-标签-source/` 前缀，按 Git 属性处理导出内容。Python 使用级别 6 压缩 tar 流，省略文件名，将 gzip 时间戳置零。运行器不执行旧标签的代码。Cosign 对压缩包和 [SLSA v1 声明](https://slsa.dev/spec/v1.2/build-provenance) 分别签名。不据此声明整个项目满足某个 SLSA 等级。
