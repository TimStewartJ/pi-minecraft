# Runs HeadlessMC fully isolated in <repo>\.headless (git-ignored): never touches %APPDATA%\.minecraft or HeadlessMC's
# per-user folders. Needs headlessmc.jar (3.0.0-RC8+) in <repo>\.headless\bin and a JDK 25 (found as tools\gradle.mjs does).
# Usage: .\hmc.ps1 <headlessmc arguments...>
#   .\hmc.ps1 launch fabric 26.3 --headless --offline -eula --server 127.0.0.1:25592 --jvm "-Xmx3G -XX:StackShadowPages=32"
$ErrorActionPreference = 'Stop'
$root = Join-Path (Resolve-Path "$PSScriptRoot\..\..") '.headless'
$env:XDG_DATA_HOME = "$root\xdg\data"
$env:XDG_CONFIG_HOME = "$root\xdg\config"
$env:XDG_STATE_HOME = "$root\xdg\state"
$env:XDG_CACHE_HOME = "$root\xdg\cache"
$java = node "$PSScriptRoot\..\gradle.mjs" --java
& $java "-Dhmc.files.mc=$root\mc" '-Dhmc.jline.enabled=false' '-Dhmc.assets.dummy=true' -jar "$root\bin\headlessmc.jar" @args
exit $LASTEXITCODE
