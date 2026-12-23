# Minting with the mint spork

A mint is an entry of the mint storage spork: an address, a number and an amount. A node counts it once the
spork holds the signatures of two different board keys that are active.

A step-by-step guide with pictures for Windows is on the wiki: [Minting tokens](https://github.com/unigrid-project/hedgehog/wiki/Guide-minting-tokens).

## What you need

- Both members' daemons run a release that takes the addresses used: an older node refuses a `0x` mint.
- A running daemon on the machine you work on. `cli` talks to it over REST on `localhost`; use `-R`, `-r` and
  `--resttoken` for another host, port or token.
- Two board members, each with their own board key. A key is read from `$HEDGEHOG_BOARD_KEY`, from
  `--key-file <path>` (a file only its owner can read) or from `-k <hex>`. Give exactly one. Prefer the first two,
  as `-k` shows the key in the list of processes. The key never leaves the machine.

## Addresses and numbers

| Address | The number is |
|---|---|
| Legacy address (base58) | a block height of the old chain, `--height` |
| EVM address (`0x` and 40 hex characters) | a time, `--time` |
| Ledger account (64 lower-case hex characters) | a time, `--time` |

A time is epoch seconds or an ISO-8601 instant with a zone, such as `2027-01-01T00:00:00Z`. A time that has
passed is refused unless `--allow-past` is given.

Give an EVM address in the mixed case that its wallet shows: the checksum in it catches a mistyped character. An
address in a single case carries no check and is refused unless `--allow-unchecked` is given. The spork keeps it
in lower case.

A legacy address is credited by a height above the snapshot tip (`tipHeight` of `GET /bootstrap`): a mint at or
below the tip is already part of the snapshot balance and adds nothing. Digits given with `--time` for a legacy
address are read as a height too.

A mint to an EVM address is counted and shown at once, whatever its time. The ledger does not make it.

Amounts are in coins, with at most eight decimals.

## Check before you sign

- An entry is named by its address and number. The same address and number replaces the amount. Another number
  adds a further mint to the same address.
- A co-signed entry cannot be removed. To take a wrong one back, set it to 0: grow it with the same address and
  number and `-D 0`, and co-sign as usual.
- A node refuses a proposal that raises the mints still to be made above the maximum supply spork. Mints of the
  old chain at or below the snapshot tip are made already and do not count. The existing coins are not added to
  the sum. With no maximum supply spork there is no limit.

## 1. The first member proposes

```
hedgehog cli gridspork-grow mint-storage --address <address> --time <time> -D <amount>
hedgehog cli gridspork-grow mint-storage --address <legacy address> --height <height> -D <amount>
```

The command shows the stored and the proposed data, then signs and sends the proposal at once. It does not ask
first. If an entry is wrong, nobody co-signs: wait the 60 minutes until the proposal is dropped, then propose
again.

Add `--first-version` only if the network holds no mint spork yet: a first version takes the place of the one
the network holds.

Several mints go into one proposal: each further `gridspork-grow` builds on the proposal that is waiting, so the
second member co-signs only the newest digest. That digest carries every entry of the proposals before it, so
the second member checks all of them.

## 2. The second member co-signs within 60 minutes

```
hedgehog cli gridspork-pending
hedgehog cli gridspork-cosign <digest>
```

`gridspork-cosign` shows what the proposal sets beside what the node holds. The key has to differ from the one
that proposed. A proposal that is not co-signed in time is dropped, and step 1 has to be done again. For the very
first mint spork, add `--first-version MINT_STORAGE`.

## 3. Check

```
hedgehog cli gridspork-get mint-storage
```

The balance of a legacy or EVM address, with the mints that are counted for it:

```
curl -k -H "Authorization: Bearer $HEDGEHOG_REST_TOKEN" https://localhost:52884/bootstrap/address/<address>
```

The token is the one the daemon was started with, or the one it generated into its data directory. The node
answers 503 while it holds no snapshot, and 404 for an address with nothing. It answers no balance for a ledger
account here.

Run both checks against a second node as well to see that the spork reached it.

## After a board key is switched off

A spork signed with a key that the board has since switched off counts for nothing: `gridspork-get mint-storage`
shows nothing and balances leave its mints out. Sign it again with two active keys:

```
hedgehog cli gridspork-renew --switched-off MINT_STORAGE
hedgehog cli gridspork-cosign --switched-off MINT_STORAGE <digest>
```

`gridspork-renew` proposes every spork the node holds again, with its data unchanged. It refuses until every
type that the switched-off key signed is named: repeat `--switched-off` for each type it lists, and co-sign every
digest.
