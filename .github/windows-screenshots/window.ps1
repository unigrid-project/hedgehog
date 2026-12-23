# Types the commands of one picture in a console window of their own and leaves the window open. What the window
# shows is written to a file, by which board-guides.ps1 checks the commands and finds the text to mark.
param([string] $Spec)

$shot = Get-Content -Raw $Spec | ConvertFrom-Json
$ui = $Host.UI.RawUI
$columns = 120

Set-Location $shot.folder
Set-Variable HOME (Split-Path $shot.folder) -Scope Global -Force
$ui.WindowTitle = $shot.title
$ui.BufferSize = New-Object System.Management.Automation.Host.Size $columns, 3000
$ui.WindowSize = New-Object System.Management.Automation.Host.Size $columns, $shot.rows
Clear-Host

$status = 0

foreach ($command in $shot.commands) {
	Write-Host -NoNewline "PS $($PWD.Path)> "
	Write-Host (($command -split "`r?`n") -join "`n>> ")
	$global:LASTEXITCODE = 0
	Invoke-Expression $command
	$status = $LASTEXITCODE
}

Write-Host -NoNewline "PS $($PWD.Path)> "
Start-Sleep -Milliseconds 500

$last = $ui.CursorPosition.Y

$rows = $shot.rows
$first = 0

# The window fits what it shows, up to the height of the screen; of a long help text only the top is shown. The
# console scrolls to its cursor, so that one goes to the top as well.
if ($shot.top) {
	[Console]::CursorVisible = $false
	$ui.CursorPosition = New-Object System.Management.Automation.Host.Coordinates 0, 0
} else {
	$rows = [math]::Min($last + 1, 62)
	$first = $last + 1 - $rows
}

$ui.WindowPosition = New-Object System.Management.Automation.Host.Coordinates 0, $first
$ui.WindowSize = New-Object System.Management.Automation.Host.Size $columns, $rows
$ui.WindowPosition = New-Object System.Management.Automation.Host.Coordinates 0, $first
Start-Sleep -Milliseconds 500

$cells = $ui.GetBufferContents((New-Object System.Management.Automation.Host.Rectangle 0, 0, ($columns - 1), $last))
$lines = for ($y = 0; $y -le $last; $y++) {
	-join $(for ($x = 0; $x -lt $columns; $x++) { $cells[$y, $x].Character })
}

@{ status = $status; rows = $rows; first = $ui.WindowPosition.Y; lines = @($lines) } | ConvertTo-Json -Depth 3 |
	Out-File -Encoding utf8 "$Spec.part"
Move-Item "$Spec.part" "$Spec.done"
Start-Sleep -Seconds 600
