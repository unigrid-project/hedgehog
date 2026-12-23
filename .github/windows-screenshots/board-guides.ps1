# Takes the pictures of the wiki guides for board members. A practice node runs on this machine with board keys made
# here, dials no other node and holds an unsigned copy of the published snapshot, so the real network and the real
# board keys have no part in it. Every command is checked, and the run fails when one answers otherwise.
param(
	[Parameter(Mandatory)] [string] $Executable,
	[Parameter(Mandatory)] [string] $Snapshot,
	[Parameter(Mandatory)] [string] $Output
)

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Windows.Forms, System.Drawing
Add-Type -Namespace Win -Name Api -MemberDefinition @'
[StructLayout(LayoutKind.Sequential)] public struct Rect { public int Left, Top, Right, Bottom; }
[StructLayout(LayoutKind.Sequential)] public struct Point { public int X, Y; }
[DllImport("user32.dll")] public static extern bool SetProcessDPIAware();
[DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr window);
[DllImport("user32.dll")] public static extern bool SetWindowPos(IntPtr window, IntPtr after, int x, int y, int cx,
	int cy, uint flags);
[DllImport("user32.dll")] public static extern bool GetClientRect(IntPtr window, out Rect rect);
[DllImport("user32.dll")] public static extern bool ClientToScreen(IntPtr window, ref Point point);
[DllImport("dwmapi.dll")] public static extern int DwmGetWindowAttribute(IntPtr window, int attribute, out Rect rect,
	int size);
'@

$columns = 120
$data = "$env:APPDATA\Unigrid\Hedgehog"
$people = 'Anna', 'Ben', 'Carol', 'Dan', 'Erin'
$work = Join-Path ([IO.Path]::GetTempPath()) 'board-guides'
$window = Join-Path $PSScriptRoot 'window.ps1'
$failures = New-Object System.Collections.Generic.List[string]

New-Item -ItemType Directory -Force $Output, $work, $data | Out-Null
[Win.Api]::SetProcessDPIAware() | Out-Null
if (!(Test-Path HKCU:\Console)) { New-Item HKCU:\Console | Out-Null }
Set-ItemProperty HKCU:\Console FaceName Consolas
Set-ItemProperty HKCU:\Console FontFamily 0x36
Set-ItemProperty HKCU:\Console FontSize 0x100000
try { Set-DisplayResolution -Width 1920 -Height 1080 -Force | Out-Null } catch { Write-Host "Resolution kept: $_" }

function Folder($person) { "C:\Users\$person\Hedgehog" }
# The program resolves no relative path against the folder it is started in, so every file has its whole path
function File($person, $name) { Join-Path (Folder $person) $name }
function Key($person) { '--key-file', (File $person 'board.key') }
function KeyOf($person, $kind) {
	(Select-String "^$kind Key: ([0-9a-f]+)" (Join-Path (Folder $person) 'board.key')).Matches[0].Groups[1].Value
}

# The picture of a window, without its shadow, and the marks around the text that the patterns find in it
function Save-Window($process, $name, $shown, $marks) {
	for ($i = 0; $i -lt 50 -and $process.MainWindowHandle -eq 0; $i++) { Start-Sleep -Milliseconds 200; $process.Refresh() }

	$handle = $process.MainWindowHandle
	$topmost = New-Object IntPtr -1
	[Win.Api]::SetWindowPos($handle, $topmost, 20, 20, 0, 0, 0x41) | Out-Null
	[Win.Api]::SetForegroundWindow($handle) | Out-Null
	Start-Sleep -Milliseconds 1200

	$frame = New-Object Win.Api+Rect
	[Win.Api]::DwmGetWindowAttribute($handle, 9, [ref] $frame, 16) | Out-Null
	$size = New-Object System.Drawing.Size ($frame.Right - $frame.Left), ($frame.Bottom - $frame.Top)
	$bitmap = New-Object System.Drawing.Bitmap $size.Width, $size.Height
	$canvas = [System.Drawing.Graphics]::FromImage($bitmap)
	$canvas.CopyFromScreen($frame.Left, $frame.Top, 0, 0, $size)

	if ($shown -and $marks) {
		$client = New-Object Win.Api+Rect
		$origin = New-Object Win.Api+Point
		[Win.Api]::GetClientRect($handle, [ref] $client) | Out-Null
		[Win.Api]::ClientToScreen($handle, [ref] $origin) | Out-Null
		$cellWidth = [math]::Floor($client.Right / $columns)
		$cellHeight = [math]::Floor($client.Bottom / $shown.rows)
		$pen = New-Object System.Drawing.Pen ([System.Drawing.Color]::FromArgb(255, 80, 80)), 2
		$text = -join $shown.lines

		foreach ($mark in $marks) {
			$found = [regex]::Matches($text, $mark) | Select-Object -Last 1
			if (!$found) { $failures.Add("$name shows nothing to mark for $mark"); continue }
			$at = $found.Index
			$end = $at + $found.Length

			while ($at -lt $end) {
				$row = [math]::Floor($at / $columns)
				$from = $at % $columns
				$to = [math]::Min($columns, $from + $end - $at)
				$y = ($row - $shown.first) * $cellHeight
				if ($y -lt 0 -or $y -ge $client.Bottom) { $failures.Add("$name has $mark outside of its window"); break }
				$canvas.DrawRectangle($pen, [int] ($origin.X - $frame.Left + $from * $cellWidth - 2),
					[int] ($origin.Y - $frame.Top + $y), [int] (($to - $from) * $cellWidth + 3), $cellHeight)
				$at += $to - $from
			}
		}
	}

	$bitmap.Save((Join-Path $Output "$name.png"), [System.Drawing.Imaging.ImageFormat]::Png)
	$canvas.Dispose()
	$bitmap.Dispose()
}

# Runs the commands as a person types them in their folder, checks what the window shows and takes its picture
function Shoot($name, $person, [string[]] $commands, $expect, $status = 0, [string[]] $marks = @(), $rows = 40,
	[switch] $top, [switch] $keep) {

	$spec = Join-Path $work "$name.json"
	$title = if ($keep) { "$person - the node" } else { "$person - PowerShell" }
	@{ folder = Folder $person; title = $title; commands = $commands; rows = $rows; top = [bool] $top } |
		ConvertTo-Json | Out-File -Encoding utf8 $spec
	$process = Start-Process powershell -PassThru -ArgumentList '-NoProfile', '-ExecutionPolicy', 'Bypass', '-File',
		"`"$window`"", "`"$spec`""

	if ($keep) {
		return $process
	}

	for ($i = 0; $i -lt 600 -and !(Test-Path "$spec.done"); $i++) { Start-Sleep -Milliseconds 200 }
	$shown = if (Test-Path "$spec.done") { Get-Content -Raw "$spec.done" | ConvertFrom-Json }

	if ($shown) {
		($shown.lines | ForEach-Object { $_.TrimEnd() }) -join "`r`n" | Out-File -Encoding utf8 (Join-Path $Output "$name.txt")
	}

	try {
		Save-Window $process $name $shown $marks
	} finally {
		Stop-Process -Id $process.Id -Force
	}

	if (!$shown) { $failures.Add("$name did not finish"); return }
	if ($shown.status -ne $status) { $failures.Add("$name ended with $($shown.status), not $status") }
	if ((-join $shown.lines) -notmatch $expect) { $failures.Add("$name does not show $expect") }
	Write-Host "Took $name"
}

# A command that needs no picture; its warnings are kept out of the answer, which can be a key
function Run($person, [string[]] $arguments) {
	Push-Location (Folder $person)
	$ErrorActionPreference = 'Continue'
	$answer = & .\hedgehog.ps1 @arguments 2> "$work\errors.txt" | Out-String
	$ErrorActionPreference = 'Stop'
	Pop-Location
	if ($LASTEXITCODE -ne 0) { throw "hedgehog $arguments ended with ${LASTEXITCODE}: $answer $(Get-Content -Raw "$work\errors.txt")" }
	$answer
}

function Digests { [regex]::Matches((Run 'Anna' @('cli', 'gridspork-pending')), '"digest" : "([0-9a-f]{128})"') |
	ForEach-Object { $_.Groups[1].Value } }

function Await($what, [scriptblock] $condition, $seconds = 120) {
	for ($i = 0; $i -lt $seconds; $i++) {
		if (& $condition) { return }
		Start-Sleep -Seconds 1
	}
	throw "Waited $seconds seconds for $what"
}

Write-Host 'Folders and keys'
foreach ($person in $people) {
	New-Item -ItemType Directory -Force (Folder $person) | Out-Null
	# The options that keep the practice node apart, so that the commands in the pictures are those of the guides
	@"
`$apart = @('--network-keys', (Get-Content '$work\keys.txt' -ErrorAction SilentlyContinue))
if (!`$apart[1]) { `$apart = @() }
if (`$args[0] -eq 'daemon') { `$apart += '--no-seeds', '-H', '127.0.0.1' }
& '$Executable' @args @apart
exit `$LASTEXITCODE
"@ | Out-File -Encoding ascii (Join-Path (Folder $person) 'hedgehog.ps1')
}

# The first run unpacks the program and tells of it in its answer, which would come into the key file
Run 'Anna' @('--help') | Out-Null

foreach ($person in 'Anna', 'Ben', 'Carol', 'Dan') {
	Run $person @('util', 'key-generate') | Out-File -Encoding ascii (Join-Path (Folder $person) 'board.key')
}

# The new member makes a key as the guide says
Shoot 'board-key-make' 'Erin' @('.\hedgehog util key-generate | Out-File -Encoding ascii board.key',
	'Select-String "Public Key" board.key',
	'(Select-String "Public Key: (\w+)" board.key).Matches[0].Groups[1].Value | Set-Clipboard', 'Get-Clipboard') `
	'Get-Clipboard\s+[0-9a-f]{250,}' -marks 'Public Key: [0-9a-f]{60,}(?=\s)'
(('Anna', 'Ben', 'Carol', 'Dan') | ForEach-Object { KeyOf $_ 'Public' }) -join ',' |
	Out-File -Encoding ascii "$work\keys.txt"

Write-Host 'The node'
Copy-Item $Snapshot "$data\bootstrap.dat"
$node = Shoot 'board-node' 'Anna' @('.\hedgehog daemon') '' -rows 14 -keep
Await 'the node' { try { Run 'Anna' @('cli', 'gridspork-list') } catch { $false } }
Save-Window $node 'board-node' $null $null

Write-Host 'The sporks that the network holds already'
$old = 'H9dcFVVmEEvxtXfQnNW4L2rhzaYKpNWhRN'
$legacy = 'H85NKRD9KEEWJS7wP5QuN2Nb5svXfnKwGK'
$unfunded = 'HBBrBZnP9FdRUdCtBfbDJ3LpuHA7y3axM8'
$evm = '0x5aAeb6053F3E94C9b9A09f33669435E7Ef1BeAed'
$soon = '2027-03-01T12:00:00Z'
$grow = 'cli', 'gridspork-grow', 'mint-storage'
$set = 'cli', 'gridspork-set'
$cosign = 'cli', 'gridspork-cosign'

Run 'Anna' ($set + 'mint-supply', '-D', '2000000000', '--first-version' + (Key 'Anna')) | Out-Null
Run 'Dan' ($cosign + '--first-version', 'MINT_SUPPLY' + (Key 'Dan') + (Digests)) | Out-Null
Run 'Anna' ($grow + '--address', '0x52908400098527886E0F7030069857D2E4169EE7', '--time', '2027-01-15T12:00:00Z',
	'-D', '1000', '--first-version' + (Key 'Anna')) | Out-Null
Run 'Anna' ($grow + '--address', $old, '--height', '3300000', '-D', '75', '--first-version' + (Key 'Anna')) | Out-Null
Run 'Ben' ($cosign + '--first-version', 'MINT_STORAGE' + (Key 'Ben') + (Digests)) | Out-Null
$old | Out-File -Encoding ascii (Join-Path (Folder 'Anna') 'approved.txt')
Run 'Anna' ($set + 'legacy-whitelist', '-D', (File 'Anna' 'approved.txt'), '--first-version' + (Key 'Anna')) | Out-Null
Run 'Ben' ($cosign + '--first-version', 'LEGACY_WHITELIST' + (Key 'Ben') + (Digests)) | Out-Null

$digest = '"digest" : "[0-9a-f]{128}"'
$cosigned = 'Co-signed [0-9a-f]{128}'
$waiting = '$waiting = $null; $waiting = .\hedgehog cli gridspork-pending | Out-String | ConvertFrom-Json',
	'$waiting | ForEach-Object { "$($_.type) $($_.digest)" }', '$waiting.digest -join " " | Set-Clipboard'

# A user name can hold a space
New-Item -ItemType Directory -Force 'C:\Users\Anna Berg' | Out-Null
Copy-Item (File 'Anna' 'board.key') 'C:\Users\Anna Berg\board.key'
Run 'Anna' @('cli', 'gridspork-renew', '--key-file', 'C:\Users\Anna Berg\board.key') | Out-Null
Run 'Dan' ($cosign + (Key 'Dan') + (Digests)) | Out-Null

Write-Host 'Getting ready'
Shoot 'board-check' 'Anna' '.\hedgehog cli gridspork-get mint-supply' '"counting" : true' -marks '"counting" : true'
Shoot 'board-error' 'Anna' `
	'.\hedgehog cli gridspork-set mint-supply -D 2500000000 --key-file $HOME\Hedgehog\bord.key' `
	'There is no board key file \S*bord.key' -status 2 -marks 'There is no board key file \S*bord.key' -rows 20 -top
# What a plain > writes is UTF-16, which no key file is
Get-Content (Join-Path (Folder 'Anna') 'board.key') | Out-File -Encoding unicode (Join-Path (Folder 'Anna') 'wide.key')
Shoot 'board-key-wide' 'Anna' '.\hedgehog cli gridspork-set mint-supply -D 2500000000 --key-file $HOME\Hedgehog\wide.key' `
	'wide.key holds more than a board key' -status 2 -rows 20 -top

Write-Host 'Minting'
Shoot 'mint-propose' 'Anna' `
	".\hedgehog cli gridspork-grow mint-storage --address $evm --time $soon -D 500 --key-file `$HOME\Hedgehog\board.key" `
	'Accepted' -marks 'Accepted', $digest
Shoot 'mint-pending' 'Ben' '.\hedgehog cli gridspork-pending' $digest `
	-marks '"type" : "MINT_STORAGE"', $digest, '"0x5aaeb[0-9a-f]+/[0-9]+" : 500'
Shoot 'board-digest' 'Anna' ($waiting + 'Get-Clipboard') 'MINT_STORAGE [0-9a-f]{128}.*Get-Clipboard\s+[0-9a-f]{128}' `
	-marks 'MINT_STORAGE [0-9a-f]{128}'
Shoot 'mint-compare' 'Ben' @('$held = $null; $held = .\hedgehog cli gridspork-get mint-storage | Out-String | ConvertFrom-Json',
	('$new = $null; $new = .\hedgehog cli gridspork-pending | Out-String | ConvertFrom-Json | ForEach-Object { $_ } | ' +
		'Where-Object type -eq "MINT_STORAGE"'),
	'function Rows($spork) { $spork.data.mints.PSObject.Properties | ForEach-Object { "$($_.Name) = $($_.Value)" } }',
	'Compare-Object (Rows $held) (Rows $new) | ForEach-Object { "$($_.SideIndicator) $($_.InputObject)" }',
	'"digest $($new.digest)"',
	'[DateTimeOffset]::FromUnixTimeSeconds(1803902400).ToString("u")') `
	'=> 0x5aaeb6053f3e94c9b9a09f33669435e7ef1beaed/1803902400 = 500 .*digest [0-9a-f]{128}.*2027-03-01 12:00:00Z' `
	-marks '=> 0x5aaeb[0-9a-f]+/1803902400 = 500', 'digest [0-9a-f]{128}', '2027-03-01 12:00:00Z'
Shoot 'mint-same-key' 'Anna' ".\hedgehog cli gridspork-cosign --key-file `$HOME\Hedgehog\board.key $(Digests)" `
	'A second, different network key has to co-sign' -status 1 `
	-marks 'refused: A second, different network key has to co-sign the spork'
Shoot 'mint-cosign' 'Ben' ".\hedgehog cli gridspork-cosign --key-file `$HOME\Hedgehog\board.key $(Digests)" $cosigned `
	-marks $cosigned
Shoot 'mint-check' 'Ben' @('$held = .\hedgehog cli gridspork-get mint-storage | Out-String | ConvertFrom-Json',
	'$held.counting', '$held.data.mints | Format-List') 'True.*0x5aaeb[0-9a-f]+/1803902400 *: 500' `
	-marks 'True(?= )', '0x5aaeb[0-9a-f]+/1803902400 *: 500'
Shoot 'mint-balance' 'Ben' @('$token = Get-Content $env:APPDATA\Unigrid\Hedgehog\rest.token',
	"curl.exe -k -H `"Authorization: Bearer `$token`" https://localhost:52884/bootstrap/address/$evm") `
	'"balance":500.00000000' -marks '"balance":500.00000000'
Shoot 'mint-tip' 'Anna' '.\hedgehog bootstrap info' 'Tip height: +3172666' -marks 'Tip height: +3172666'
Shoot 'mint-legacy' 'Anna' `
	".\hedgehog cli gridspork-grow mint-storage --address $legacy --height 3400000 -D 250 --key-file `$HOME\Hedgehog\board.key" `
	'Accepted' -marks 'Accepted', $digest
Run 'Ben' ($cosign + (Key 'Ben') + (Digests)) | Out-Null
Shoot 'mint-cancel' 'Anna' `
	".\hedgehog cli gridspork-grow mint-storage --address $evm --time $soon -D 0 --key-file `$HOME\Hedgehog\board.key" `
	'Accepted' -marks 'Accepted', '"0x5aaeb[0-9a-f]+/[0-9]+" : 0'
Run 'Ben' ($cosign + (Key 'Ben') + (Digests)) | Out-Null
Shoot 'mint-mistyped' 'Anna' `
	".\hedgehog cli gridspork-grow mint-storage --address $($evm -replace 'ed$', 'ee') --time $soon -D 500 --key-file `$HOME\Hedgehog\board.key" `
	'does not hold the checksum' -status 2 -marks 'does not hold the checksum of its mixed case' -rows 14 -top

Write-Host 'The maximum supply'
Shoot 'supply-propose' 'Anna' '.\hedgehog cli gridspork-set mint-supply -D 2500000000 --key-file $HOME\Hedgehog\board.key' 'Accepted' `
	-marks 'Accepted', $digest
Shoot 'supply-pending' 'Ben' '.\hedgehog cli gridspork-pending' '"maxSupply" : 2500000000' `
	-marks $digest, '"maxSupply" : 2500000000'
Shoot 'supply-cosign' 'Ben' ".\hedgehog cli gridspork-cosign --key-file `$HOME\Hedgehog\board.key $(Digests)" $cosigned `
	-marks '"maxSupply" : 2500000000', $cosigned
Shoot 'supply-limit' 'Anna' `
	".\hedgehog cli gridspork-grow mint-storage --address $evm --time $soon -D 3000000000 --key-file `$HOME\Hedgehog\board.key" `
	'above the maximum supply of 2500000000' -status 1 -marks '400 Bad Request'

Write-Host 'The legacy addresses'
"# Approved in December`r`n$old`r`n$legacy   # added now" |
	Out-File -Encoding ascii (Join-Path (Folder 'Anna') 'approved.txt')
$notepad = Start-Process notepad -PassThru -ArgumentList (Join-Path (Folder 'Anna') 'approved.txt')
Start-Sleep -Seconds 2
$notepad.Refresh()
[Win.Api]::SetWindowPos($notepad.MainWindowHandle, [IntPtr]::Zero, 20, 20, 800, 320, 0x40) | Out-Null
Save-Window $notepad 'whitelist-notepad' $null $null
Stop-Process -Id $notepad.Id -Force
"$old`r`n$unfunded" | Out-File -Encoding ascii (Join-Path (Folder 'Anna') 'wrong.txt')
Shoot 'whitelist-unfunded' 'Anna' '.\hedgehog cli gridspork-set legacy-whitelist -D $HOME\Hedgehog\wrong.txt --key-file $HOME\Hedgehog\board.key' `
	'hold no funds in the legacy snapshot' -status 1 -marks 'hold no funds in the legacy snapshot: H[0-9A-Za-z]{33}'
$compare = @(
	'$digits = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"',
	@'
function Hash($address) {
    $number = [bigint] 0
    foreach ($c in $address.ToCharArray()) { $number = $number * 58 + $digits.IndexOf($c) }
    $hex = $number.ToString("x50")
    $hex.Substring($hex.Length - 48, 40)
}
'@,
	'$listed = Get-Content approved.txt | ForEach-Object { ($_ -split "#")[0].Trim() } | Where-Object { $_ }',
	('$new = $null; $new = .\hedgehog cli gridspork-pending | Out-String | ConvertFrom-Json | ForEach-Object { $_ } | ' +
		'Where-Object type -eq "LEGACY_WHITELIST"'),
	'$held = $null; $held = .\hedgehog cli gridspork-get legacy-whitelist | Out-String | ConvertFrom-Json',
	'$proposed = @($new.data.approvedLegacyAddresses | Where-Object { $_ })',
	'$wrong = Compare-Object @($listed | ForEach-Object { Hash $_ } | Sort-Object -Unique) $proposed',
	('$held.data.approvedLegacyAddresses | Where-Object { $new -and $_ -and $proposed -notcontains $_ } | ' +
		'ForEach-Object { "REMOVED $_" }'),
	('if (!$new) { "NO LIST WAITS" } elseif ($wrong) { "DIFFERENT, do not co-sign" } ' +
		'else { "Same list, $($proposed.Count) addresses, digest $($new.digest)" }'))
Copy-Item (Join-Path (Folder 'Anna') 'approved.txt') (Folder 'Ben')
# The check never calls a list right that is not there, and names the addresses that a proposal leaves out
Shoot 'whitelist-none' 'Ben' $compare '} +NO LIST WAITS *PS'
$legacy | Out-File -Encoding ascii (Join-Path (Folder 'Anna') 'short.txt')
Run 'Anna' ($set + 'legacy-whitelist', '-D', (File 'Anna' 'short.txt') + (Key 'Anna')) | Out-Null
Shoot 'whitelist-removed' 'Ben' $compare 'REMOVED [0-9a-f]{40} .*} +DIFFERENT, do not co-sign *PS'
Shoot 'whitelist-propose' 'Anna' '.\hedgehog cli gridspork-set legacy-whitelist -D $HOME\Hedgehog\approved.txt --key-file $HOME\Hedgehog\board.key' `
	'Accepted' -marks 'Accepted', $digest
Shoot 'whitelist-compare' 'Ben' $compare 'Same list, 2 addresses, digest [0-9a-f]{128}' `
	-marks 'Same list, 2 addresses, digest [0-9a-f]{128}'
# An address that stands twice in the file is one address
Add-Content (Join-Path (Folder 'Ben') 'approved.txt') $legacy
Shoot 'whitelist-twice' 'Ben' $compare 'Same list, 2 addresses, digest [0-9a-f]{128}'
Shoot 'whitelist-cosign' 'Ben' ".\hedgehog cli gridspork-cosign --key-file `$HOME\Hedgehog\board.key $(Digests)" $cosigned `
	-marks $cosigned
Shoot 'whitelist-check' 'Ben' @('$token = Get-Content $env:APPDATA\Unigrid\Hedgehog\rest.token',
	"curl.exe -k -H `"Authorization: Bearer `$token`" https://localhost:52884/gridspork/legacy-whitelist/$legacy") `
	'"approved":true' -marks '"approved":true'

Write-Host 'The board keys'
Shoot 'keys-renew' 'Anna' (@('.\hedgehog cli gridspork-renew --key-file $HOME\Hedgehog\board.key') + $waiting) 'Accepted' `
	-marks 'MINT_SUPPLY [0-9a-f]{128}', 'MINT_STORAGE [0-9a-f]{128}', 'LEGACY_WHITELIST [0-9a-f]{128}'
Shoot 'keys-renew-check' 'Ben' @($waiting[0],
	('function Lines($data) { ($data | ConvertTo-Json -Depth 9) -split "\r?\n" | ' +
		'ForEach-Object { $_.Trim(" ,") } | Sort-Object }'),
	@'
foreach ($one in $waiting) {
    $name = $one.type.ToLower().Replace("_", "-")
    $held = $null; $held = .\hedgehog cli gridspork-get $name | Out-String | ConvertFrom-Json
    $same = $held -and !(Compare-Object @(Lines $held.data) @(Lines $one.data))
    "$name unchanged: $same, digest $($one.digest)"
}
'@) '(unchanged: True, digest [0-9a-f]{128}.*){3}' -marks 'mint-storage unchanged: True', 'mint-supply unchanged: True',
	'legacy-whitelist unchanged: True'
Shoot 'keys-renew-cosign' 'Ben' ".\hedgehog cli gridspork-cosign --key-file `$HOME\Hedgehog\board.key $((Digests) -join ' ')" `
	"($cosigned.*){3}" -marks $cosigned
Await 'the first save of the spork database' { Test-Path "$data\spork.db" } 300

$copy = 'Copy-Item $env:APPDATA\Unigrid\Hedgehog\spork.db spork-copy.db'
Shoot 'keys-propose' 'Anna' @($copy, "`$add = `"$(KeyOf 'Erin' 'Public')`"", "`$remove = `"$(KeyOf 'Dan' 'Public')`"",
	('.\hedgehog util board-keys propose --spork-db $HOME\Hedgehog\spork-copy.db --activate $add --deactivate $remove ' +
		'--output $HOME\Hedgehog\change.json')) 'quorum: 3 of the 4 keys' -marks 'quorum: 3 of the 4 keys active before it'
$approve = '.\hedgehog util board-keys approve $HOME\Hedgehog\change.json --spork-db $HOME\Hedgehog\spork-copy.db --key-file $HOME\Hedgehog\board.key'
$before = 'Anna'

foreach ($person in 'Anna', 'Ben', 'Carol', 'Erin') {
	if ($person -ne $before) { Copy-Item (Join-Path (Folder $before) 'change.json') (Folder $person) }

	if ($person -eq 'Erin') {
		Shoot 'keys-approve' $person @($copy, $approve) 'added keys that approved it: 1 of 1' `
			-marks 'approvals: 3 of the 3 that the keys before it need', 'added keys that approved it: 1 of 1'
	} else {
		Copy-Item "$data\spork.db" (Join-Path (Folder $person) 'spork-copy.db') -Force
		Run $person ('util', 'board-keys', 'approve', (File $person 'change.json'), '--spork-db',
			(File $person 'spork-copy.db') + (Key $person)) | Out-Null
	}

	$before = $person
}

Copy-Item (Join-Path (Folder 'Erin') 'change.json') (Folder 'Anna') -Force
Shoot 'keys-set' 'Anna' (@('.\hedgehog cli gridspork-set board-keys -D $HOME\Hedgehog\change.json --first-version --key-file $HOME\Hedgehog\board.key') +
	$waiting) $digest -marks 'BOARD_KEYS [0-9a-f]{128}'
Shoot 'keys-cosign' 'Erin' ".\hedgehog cli gridspork-cosign --first-version BOARD_KEYS --key-file `$HOME\Hedgehog\board.key $(Digests)" `
	$cosigned -marks $cosigned
$added = (KeyOf 'Erin' 'Public').Substring(0, 16)
$removed = (KeyOf 'Dan' 'Public').Substring(0, 16)
Shoot 'keys-check' 'Ben' @('$keys = .\hedgehog cli gridspork-get board-keys | Out-String | ConvertFrom-Json',
	'$keys.active | ForEach-Object { $_.Substring(0, 16) }', '$keys.inactive | ForEach-Object { $_.Substring(0, 16) }') `
	"$added.*$removed" -marks $added, $removed

# The guide says that the node runs on without its window, and how to stop it
$open = { Get-NetTCPConnection -LocalPort 52884 -State Listen -ErrorAction SilentlyContinue }
$node.Refresh()
$node.CloseMainWindow() | Out-Null
if (!$node.WaitForExit(30000)) { $failures.Add('The window of the node did not close') }
Start-Sleep -Seconds 15
if (!(& $open)) { $failures.Add('The node ended with its window') }
Run 'Anna' @('cli', 'stop') | Out-Null

for ($i = 0; $i -lt 60 -and (& $open); $i++) { Start-Sleep -Seconds 1 }

if (& $open) { $failures.Add('The node still runs after cli stop') }
Stop-Process -Id $node.Id -Force -ErrorAction SilentlyContinue
Get-Process hedgehog* -ErrorAction SilentlyContinue | Stop-Process -Force

if ($failures.Count -gt 0) {
	$failures | ForEach-Object { Write-Host "FAILED: $_" }
	throw "$($failures.Count) checks failed"
}

Write-Host 'All pictures taken'
