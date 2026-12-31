# Wake history controls and storage tests

This fork keeps the original detection and attribution algorithms. The main change is how the app schedules collection and persists its results. The Room schema remains at version 4. Existing preferences without the new fields select Automatic, 30 minutes and 50,000 raw events.

## Who may run a check

| Trigger | Automatic | Manual | Off |
| --- | --- | --- | --- |
| Periodic task | Yes | Cancelled | Cancelled |
| Explicit Check now | Yes | One attempt | Hidden |
| Startup, access, package or rule change | Reconcile and collect | Maintain rules | Maintain rules |
| New automatic rules from wake evidence | During checks | During an explicit check | None |

A worker re-reads the policy after entering the serialized reconciliation path, before capture. Old requests without the new button marker have no manual privilege. A check already past this point may complete. Rule maintenance still needs privileged access. It can synchronize user IFW rules, remove obsolete firewall entries and write small status changes. Manual component controls remain independent. Other WorkManager tasks still run.

The intervals are 30 minutes and 1, 3, 6, 12 or 24 hours. WorkManager can defer jobs. Longer intervals can delay enforcement and miss events. The raw event cap can be 5,000, 10,000, 25,000 or 50,000. A lower cap discards excess older events at the next import. It can shorten the evidence window or make a cleanup write more data. The original 14-day time window is unchanged. The cap applies to WakeRecord only.

## Persistence

- Compare relations and continuations against affected keys in one transaction. Read both endpoints before applying mutations, in batches compatible with the 999-variable limit. Update relation payloads without replacing their keys.
- Compare each process-statistics period by its full primary keys. For each recomputed local-day range, update differing findings and verdicts and remove stale rows only in scope. Expiration remains a separate step.
- Keep replayable event IDs. For periodic snapshots that bypass event deduplication, one marker per evicted timestamp in each trim batch preserves the lower bound used in detection.
- Update the last-seen timestamps for previously indexed packages in a single transaction. New revisions still get their complete first scan.
- Keep aggregate row counts in RAM for the life of the app process. They cover relation, continuation, daily finding and verdict reconciliation. They exclude import, expiration, SQLite indexes, process snapshots and filesystem metadata. A written row can touch several pages. Counts alone cannot establish bytes or flash wear.

## Reproduce the comparison

Run `python3 tools/benchmark_wake_writes.py`. The script creates disposable databases using the checked-in Room schema and deterministic synthetic rows. It compares old and new SQL operations for 20,000 relations and 4,000 continuations. A changed relation gets a new process ID. Its outgoing continuation, if any, disappears. Both implementations must produce the expected set of rows. The script resets the WAL after seeding, disables automatic checkpointing for the transaction, then measures WAL file length before closing SQLite.

| Relations changed | Original WAL, bytes | Updated WAL, bytes |
| ---: | ---: | ---: |
| 0% | 6,077,032 | 0 |
| 1% | 6,077,032 | 1,223,672 |
| 10% | 6,048,192 | 4,161,232 |
| 100% | 5,986,392 | 4,317,792 |

These results used SQLite 3.55.0 and 4 KiB pages. Other SQLite versions can produce different layouts. The comparison models two tables only. A complete check also imports system events and snapshots, maintains other tables, synchronizes rules and checkpoints SQLite. Measure several comparable cycles on the target device before estimating daily savings. Separate ordinary periodic runs from package updates, restarts and the initial scan.

## Verify the app

Run the branch workflow or the selected Gradle tasks in [WakeCollection.yml](../.github/workflows/WakeCollection.yml). The debug APK uses `com.merxury.blocker.debug` and a debug signing key. It has separate preferences and cannot upgrade the upstream package in place. Two copies with privileged access can still affect the same system rules. Keep only one active rule manager when testing.

Use the owner profile of an isolated device with no production rules for functional checks. Confirm that Automatic keeps one periodic request after a restart. In Manual, check that a package event cannot import history and the explicit button can. In Off, check that an old manual request is ignored. Compare stored rule state and the actual firewall outcome separately. Test history trimming only on disposable data.
