# Raises the UAC consent prompt for `shoesd install` (or `uninstall`) and
# reports how it went through the exit code. Run by UacElevation
# (Elevation.kt), which substitutes __BINARY__ with the bundled shoesd.exe's
# absolute path and __VERB__ with `install` or `uninstall`, each as a
# single-quoted PowerShell literal, and passes the result as -EncodedCommand.
#
# Exit codes:
#   1223  ERROR_CANCELLED: the user answered No or closed the prompt
#   1     Start-Process itself failed; the output carries KVN-ELEVATION-FAILED:
#   other whatever `shoesd install` exited with
$ErrorActionPreference = 'Stop'
# Otherwise a first run writes "Preparing modules for first use." to stderr as
# CLIXML, which the caller merges into the output it shows a user.
$ProgressPreference = 'SilentlyContinue'

# -Wait waits for the installer, which is what the caller's timeout bounds.
# Hidden because shoesd.exe is a console program and would flash a window.
$launch = @{
    FilePath     = __BINARY__
    ArgumentList = __VERB__
    Verb         = 'RunAs'
    Wait         = $true
    PassThru     = $true
    WindowStyle  = 'Hidden'
}

try {
    $p = Start-Process @launch
} catch {
    # A dismissed prompt is a Win32Exception with ERROR_CANCELLED, wrapped in
    # an InvalidOperationException. Matched by number, not by message: the
    # message is localised.
    $e = $_.Exception
    while ($e -and -not ($e -is [System.ComponentModel.Win32Exception])) {
        $e = $e.InnerException
    }
    if ($e -and $e.NativeErrorCode -eq 1223) { exit 1223 }
    Write-Output ('KVN-ELEVATION-FAILED: ' + $_.Exception.Message)
    exit 1
}
exit $p.ExitCode
