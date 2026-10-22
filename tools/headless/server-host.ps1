# Hosts a throwaway local test server so its console can be driven from other shells: lines appended to
# console-in.txt are sent to the server's stdin; its output goes to console-out.log. Send "stop" to shut it down cleanly.
# The console is for test setup and checks only; the NPC never uses commands.
# Usage: .\server-host.ps1 [-Dir <server dir containing server.jar>]
param(
	[string]$Dir = (Join-Path (Resolve-Path "$PSScriptRoot\..\..") '.headless\xdg\data\headlessmc\server\npc-test')
)
$ErrorActionPreference = 'Stop'
$in = "$Dir\console-in.txt"
$out = "$Dir\console-out.log"
Set-Content $in '' -Encoding ascii
Set-Content $out '' -Encoding utf8

$psi = [Diagnostics.ProcessStartInfo]::new("$env:USERPROFILE\.jdks\jdk-25.0.3+9\bin\java.exe")
foreach ($a in '-Xmx2G', '-jar', 'server.jar', 'nogui') { $psi.ArgumentList.Add($a) }
$psi.WorkingDirectory = $Dir
$psi.UseShellExecute = $false
$psi.RedirectStandardInput = $true
$psi.RedirectStandardOutput = $true
$psi.RedirectStandardError = $true
$proc = [Diagnostics.Process]::new()
$proc.StartInfo = $psi
$writer = [IO.StreamWriter]::new($out, $true)
$writer.AutoFlush = $true
$handler = { if ($null -ne $EventArgs.Data) { $Event.MessageData.WriteLine($EventArgs.Data) } }
Register-ObjectEvent $proc OutputDataReceived -Action $handler -MessageData $writer | Out-Null
Register-ObjectEvent $proc ErrorDataReceived -Action $handler -MessageData $writer | Out-Null
$null = $proc.Start()
$proc.BeginOutputReadLine()
$proc.BeginErrorReadLine()
"server pid $($proc.Id)"

$sent = 0
while (-not $proc.HasExited) {
	$lines = @(Get-Content $in -ErrorAction SilentlyContinue | Where-Object { $_ -ne '' })
	for (; $sent -lt $lines.Count; $sent++) {
		$proc.StandardInput.WriteLine($lines[$sent])
		$proc.StandardInput.Flush()
	}
	Start-Sleep -Milliseconds 250
}
"server exited with $($proc.ExitCode)"
$writer.Dispose()
