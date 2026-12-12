# Repository privacy and historical cleanup

Reviewed 12 December 2026. Treat the removed analytics file as potentially personal. Its origin is unconfirmed.
The current tree excludes the historical export, local connector configuration, IDE deployment target and device
manager state. The ignored filename patterns cover research files and backups. Renamed files can bypass them.
Use only generated fixtures such as the output of PilotExportFixtureTest. Never paste real records into issues,
build artifacts, test data or logs.

## Follow-up for the owner

1. Check the affected file names and historical revisions privately. The review of reachable filenames and common
   credential markers found local paths, device metadata and an old export. Pattern checks cannot rule out secrets.
   Record who may have received copies. If credentials were exposed, revoke and rotate them before any history work.
2. Confirm the origin of the export and decide whether the data warrants removal from history. Record the decision
   and approval in a private incident record. Do not put personal details in the issue tracker.
3. If removal is approved, agree a freeze window and contact collaborators. Preserve a restricted recovery copy.
   Inventory every affected branch, tag, release, pull request, fork, cache and build artifact. Test the proposed
   cleanup on an isolated mirror and verify retained source trees and builds before changing published references.
4. Obtain separate approval for changing history. Coordinate cleanup of cached views and copies with the host and
   fork owners. Tell contributors when to re-clone and how to port unmerged changes without reintroducing old data.
5. Recheck the affected paths and identifiers across published references and document remaining copies and limits.
   Deleting the files from the current tree leaves previous revisions and external copies intact.

This is a proposed plan. No history rewrite or assertion of owner approval is included.
