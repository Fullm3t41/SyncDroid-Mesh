param(
    [Parameter(Mandatory=$true)][string]$Compiler,
    [Parameter(Mandatory=$true)][string]$Preflight
)
# Checks that install preflight asks a running SyncDows to quit instead of silently timing out.
# A stub with its own process name stands in for the app, so a real SyncDows is never touched.
$ErrorActionPreference = 'Stop'
$fixture = Join-Path ([IO.Path]::GetTempPath()) ("SyncDows preflight test ' " + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $fixture | Out-Null
$stubName = 'SyncDowsPreflightStub' + [Guid]::NewGuid().ToString('N').Substring(0, 8)
$stubs = @()

function Wait-Exit($process, [int]$seconds, [string]$what) {
    if (-not $process.WaitForExit($seconds * 1000)) {
        try { $process.Kill() } catch { }
        throw "$what did not finish within $seconds seconds"
    }
    $process.WaitForExit()
}

function Invoke-Preflight([string]$name, [string[]]$extra) {
    $log = Join-Path $fixture "$name.log"
    $arguments = @(
        '--source', ('"{0}"' -f (Join-Path $fixture 'no-legacy-data')),
        '--destination', ('"{0}"' -f (Join-Path $fixture 'data')),
        '--log', ('"{0}"' -f $log),
        '--process-name', $stubName
    ) + $extra
    $process = Start-Process -FilePath $Preflight -ArgumentList $arguments -PassThru
    Wait-Exit $process 60 "Preflight ($name)"
    return @{ ExitCode = $process.ExitCode; Log = (Get-Content -LiteralPath $log -Raw) }
}

try {
    $source = Join-Path $fixture 'Stub.cs'
    @'
using System;
using System.IO;
using System.Net;
using System.Net.Sockets;
using System.Threading;
class Stub {
    static int Main(string[] args) {
        bool obey = args[1] == "obey";
        TcpListener listener = new TcpListener(IPAddress.Loopback, 0);
        listener.Start();
        string token = Guid.NewGuid().ToString("N") + Guid.NewGuid().ToString("N");
        Directory.CreateDirectory(Path.GetDirectoryName(args[0]));
        File.WriteAllText(args[0], ((IPEndPoint)listener.LocalEndpoint).Port + "\n" + token + "\n");
        if (!obey) { Thread.Sleep(120000); return 0; }
        using (TcpClient client = listener.AcceptTcpClient())
        using (StreamReader reader = new StreamReader(client.GetStream()))
        using (StreamWriter writer = new StreamWriter(client.GetStream())) {
            bool quit = reader.ReadLine() == token + " QUIT";
            writer.Write(quit ? "OK\n" : "NO\n");
            writer.Flush();
            if (!quit) { Thread.Sleep(120000); return 1; }
        }
        Thread.Sleep(1500); // Simulate the worker finishing its shutdown.
        return 0;
    }
}
'@ | Set-Content -LiteralPath $source
    $stub = Join-Path $fixture "$stubName.exe"
    & $Compiler /nologo /target:winexe "/out:$stub" $source
    if ($LASTEXITCODE -ne 0) { throw 'Preflight stub compilation failed' }
    $endpoint = Join-Path $fixture 'data\worker.endpoint'

    # 1. A running app that accepts QUIT is closed and preflight passes.
    $obeying = Start-Process -FilePath $stub -ArgumentList @(('"{0}"' -f $endpoint), 'obey') -PassThru
    $stubs += $obeying
    for ($i = 0; $i -lt 50 -and -not (Test-Path -LiteralPath $endpoint); $i++) { Start-Sleep -Milliseconds 100 }
    $timer = [Diagnostics.Stopwatch]::StartNew()
    $result = Invoke-Preflight 'obeys' @('--quiet')
    if ($result.ExitCode -ne 0) { throw "Preflight failed although the app quit: $($result.Log)" }
    if ($result.Log -notmatch 'quit request acknowledged' -or $result.Log -notmatch 'SyncDows closed') {
        throw "Preflight did not log the quit request: $($result.Log)"
    }
    if (-not $obeying.HasExited) { throw 'The stub app was not closed' }
    if ($timer.Elapsed.TotalSeconds -gt 30) { throw 'Preflight took too long to close the app' }
    Remove-Item -LiteralPath $endpoint -Force -ErrorAction SilentlyContinue

    # 2. An app that cannot be asked to quit fails fast with a clear, logged reason (no 2-minute hang).
    $stuck = Start-Process -FilePath $stub -ArgumentList @(('"{0}"' -f $endpoint), 'ignore') -PassThru
    $stubs += $stuck
    for ($i = 0; $i -lt 50 -and -not (Test-Path -LiteralPath $endpoint); $i++) { Start-Sleep -Milliseconds 100 }
    Set-Content -LiteralPath $endpoint -Value "1`nnot-a-valid-token"
    $timer.Restart()
    $result = Invoke-Preflight 'stuck' @('--quiet')
    if ($result.ExitCode -ne 20) { throw "Preflight should fail while the app runs, got $($result.ExitCode)" }
    if ($result.Log -notmatch 'still running') { throw "Preflight did not explain the failure: $($result.Log)" }
    if ($timer.Elapsed.TotalSeconds -gt 40) { throw 'Preflight waited too long for an unresponsive app' }
    $stuck.Kill()

    # 3. --ui-auto outside a Burn setup must never block on a dialog.
    $result = Invoke-Preflight 'ui-auto' @('--ui-auto', '--skip-process-wait', '--install-path', 'relative\path')
    if ($result.ExitCode -ne 20) { throw "Preflight accepted a relative install path: $($result.Log)" }
    if ($result.Log -notmatch 'Setup UI: (unattended|unknown)') { throw "Preflight did not log its UI mode: $($result.Log)" }
} finally {
    foreach ($process in $stubs) { if (-not $process.HasExited) { try { $process.Kill() } catch { } } }
    Start-Sleep -Milliseconds 300
    Remove-Item -LiteralPath $fixture -Recurse -Force -ErrorAction SilentlyContinue
}
