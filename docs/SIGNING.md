# MoPulse 正式签名

自 2.1.8（218）起，所有正式版本使用同一把 RSA 4096 密钥。证书有效至 2106-12-27。别名为 `mopulse`。证书 SHA-256 为 `62b7df24237b3e451aaafb3665c474a4abbf969ff9124e6bded14bcb2cb8bc94`。

## GitHub Actions

仓库管理员在可信电脑上用 GitHub CLI 登录具备 Actions Secrets 写入权限的账号。将离线密钥库和密码文件保存在仓库外，使用实际路径运行以下命令。密码文件只含一行密码。

```bash
set -euo pipefail
repo=denglongfa831-cmyk/Mo-Pulse
store=/private/path/MoPulse-Release.p12
password=/private/path/MoPulse-Release-password.txt
cert=$(keytool -exportcert -keystore "$store" -alias mopulse -storepass:file "$password" | openssl dgst -sha256 -r)
[[ ${cert%% *} == 62b7df24237b3e451aaafb3665c474a4abbf969ff9124e6bded14bcb2cb8bc94 ]]
openssl base64 -A -in "$store" | gh secret set MOPULSE_KEYSTORE_BASE64 -R "$repo"
gh secret set MOPULSE_STORE_PASSWORD -R "$repo" < "$password"
gh secret list -R "$repo"
```

[仓库 Secrets](https://github.com/denglongfa831-cmyk/Mo-Pulse/settings/secrets/actions) 中应有上述两个名称。不要把密码写进终端命令或复制到日志。Base64 是编码，必须像私钥一样保密。密钥库与密码的离线副本请分开保管，GitHub 无法导出已保存的 Secret。

有构建相关变更推送到 main 时，`MoPulse ARM64` 工作流会自动运行，也可通过 Actions 在 main 手动运行。工作流运行单元测试、Lint 和 R8，验证正式证书与 16 KB 对齐后，只上传签名 APK 为构建产物。缺少任一 Secret 时，工作流会发出警告并跳过签名和上传。发布者核对版本后再更新 `releases/` 和 README。限制 main 写入权限，合入前应审核工作流与签名脚本。

## 本地发布

在 Linux 上配置 JDK 21、Android SDK 和 `ANDROID_HOME`。使用上文的文件路径变量，在仓库根目录运行以下命令。

```bash
./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease
tools/sign-release.sh "$store" "$password"
```

产物在 `app/build/signed/`。缺少密钥或证书不符时停止发布。不要用调试签名、默认验收包或新生成的密钥替代正式签名。
