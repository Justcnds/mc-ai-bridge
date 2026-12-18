$ErrorActionPreference = "Stop"

$ProjectDir = $PSScriptRoot
$JdkBin = "C:\Program Files\Java\jdk-17.0.1\bin"
$Javac = Join-Path $JdkBin "javac.exe"
$JarTool = Join-Path $JdkBin "jar.exe"

$McRoot = $(if($env:MC_DIR){$env:MC_DIR}else{"$env:APPDATA\.minecraft"})
$McInstance = Join-Path $McRoot "versions\1.20.4-Fabric_0.17.2 拍摄建筑服务器"
$McIntermediary = Get-ChildItem -LiteralPath (Join-Path $McInstance ".fabric\remappedJars") -Recurse -Filter "client-intermediary.jar" -ErrorAction SilentlyContinue | Select-Object -Last 1 -ExpandProperty FullName
$LoaderJar = Get-ChildItem -LiteralPath (Join-Path $McRoot "libraries\net\fabricmc\fabric-loader") -Recurse -Filter "fabric-loader-*.jar" | Sort-Object Name | Select-Object -Last 1 -ExpandProperty FullName
$FabJars = Get-ChildItem -LiteralPath (Join-Path $McInstance ".fabric\processedMods") -Filter "fabric-*.jar" | ForEach-Object { $_.FullName }
$ModsDir = Join-Path $McInstance "mods"
$ModMenuJar = Get-ChildItem -LiteralPath $ModsDir -File | Where-Object { $_.Name -like "*modmenu*.jar" } | Select-Object -First 1 -ExpandProperty FullName
$CnHubJar = "$PSScriptRoot\..\mc-cn-hub\build\libs\mc-cn-hub-shell.jar"

$LibRoot = Join-Path $McRoot "libraries"
$CompileJars = @(
    $CnHubJar,
    $ModMenuJar,
    $McIntermediary,
    $LoaderJar,
    (Join-Path $LibRoot "com\google\code\gson\gson\2.10.1\gson-2.10.1.jar"),
    (Join-Path $LibRoot "org\slf4j\slf4j-api\2.0.7\slf4j-api-2.0.7.jar"),
    (Join-Path $LibRoot "com\google\guava\guava\32.1.2-jre\guava-32.1.2-jre.jar"),
    (Join-Path $LibRoot "com\mojang\brigadier\1.2.9\brigadier-1.2.9.jar"),
    (Join-Path $LibRoot "com\mojang\datafixerupper\6.0.8\datafixerupper-6.0.8.jar"),
    (Join-Path $LibRoot "com\mojang\authlib\6.0.52\authlib-6.0.52.jar"),
    (Join-Path $LibRoot "it\unimi\dsi\fastutil\8.5.12\fastutil-8.5.12.jar"),
    (Join-Path $LibRoot "io\netty\netty-buffer\4.1.97.Final\netty-buffer-4.1.97.Final.jar"),
    (Join-Path $LibRoot "io\netty\netty-common\4.1.97.Final\netty-common-4.1.97.Final.jar")
) + $FabJars

foreach ($j in $CompileJars) {
    if (-not (Test-Path -LiteralPath $j)) {
        throw "Missing compile dependency JAR: $j"
    }
}

$BuildDir = Join-Path $ProjectDir "build"
$ModClasses = Join-Path $BuildDir "classes\mod"
$ToolsClasses = Join-Path $BuildDir "classes\tools"
$LibsOut = Join-Path $BuildDir "libs"

if (Test-Path -LiteralPath $BuildDir) {
    Remove-Item -LiteralPath $BuildDir -Recurse -Force
}
New-Item -ItemType Directory -Path $ModClasses -Force | Out-Null
New-Item -ItemType Directory -Path $ToolsClasses -Force | Out-Null
New-Item -ItemType Directory -Path $LibsOut -Force | Out-Null

$Classpath = $CompileJars -join ";"
$ModSources = Get-ChildItem -Path (Join-Path $ProjectDir "src\main\java") -Recurse -Filter "*.java" |
    Select-Object -ExpandProperty FullName

Write-Host "[build] Compiling mod sources ($($ModSources.Count) files)..."
& $Javac --release 17 -encoding UTF-8 -Xlint:unchecked -cp $Classpath -d $ModClasses $ModSources
if ($LASTEXITCODE -ne 0) {
    throw "Mod compilation failed with exit code $LASTEXITCODE"
}

Write-Host "[build] Copying resources..."
$ResDir = Join-Path $ProjectDir "src\main\resources"
Copy-Item -Path (Join-Path $ResDir "*") -Destination $ModClasses -Recurse -Force

$OutJar = Join-Path $LibsOut "mc-ai-bridge-1.0.0.jar"
$HotJar = Join-Path $LibsOut "mc-ai-bridge-hot.jar"
$Manifest = Join-Path $ResDir "META-INF\MANIFEST.MF"

Write-Host "[build] Packaging $OutJar..."
& $JarTool cfm $OutJar $Manifest -C $ModClasses .
if ($LASTEXITCODE -ne 0) {
    throw "JAR packaging failed with exit code $LASTEXITCODE"
}

Copy-Item -LiteralPath $OutJar -Destination $HotJar -Force
$InstalledJar = Join-Path $ModsDir "mc-ai-bridge-1.0.0.jar"
try {
    Copy-Item -LiteralPath $OutJar -Destination $InstalledJar -Force
    Write-Host "[build] Installed to mods folder: $InstalledJar"
} catch {
    Write-Warning "[build] Could not overwrite $InstalledJar (locked by running MC): $($_.Exception.Message)"
}
Write-Host "[build] Hot-attach JAR ready: $HotJar"

$ToolSources = Get-ChildItem -Path (Join-Path $ProjectDir "src\tools\java") -Recurse -Filter "*.java" |
    Select-Object -ExpandProperty FullName
Write-Host "[build] Compiling HotAttach helper..."
& $Javac --release 17 -encoding UTF-8 -d $ToolsClasses $ToolSources
if ($LASTEXITCODE -ne 0) {
    throw "HotAttach compilation failed with exit code $LASTEXITCODE"
}

Write-Host "[build] SUCCESS"
