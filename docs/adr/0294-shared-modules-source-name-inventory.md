# 0294. Shared modules name a source only where an inventory says so

Status: Accepted

## Context

Shared code that branches on a source's name serves the sources its author thought of. A new built-in, a Custom Site or an extension then silently misses the behavior, and review has to notice. Asking what a post, its media or its adapter offers works for every source, but some facts do belong to one provider, such as ugoira being Pixiv's animation format, so a plain ban would only be worked around.

## Decision

- `config/quality/source-name-inventory.json` lists every file in the shared modules' `src/main` that names a source, with how many times it does and the record that explains why. The shared modules are `media-kit`, `feed-kit`, `app-logic` and the search, Discover, Library, series and Viewer features.
- A name is a `SourceKey` constant, `isCustomSite` or `isExtensionSource`. Every mention counts, imports included; comments and string contents do not.
- `shared_code_names_only_inventoried_sources` fails when a file names sources more often than its entry allows, or less often, when a listed file is gone, and when an entry's record does not exist. Failing on a lower count makes each removal lower the entry, so the room it leaves cannot be refilled unnoticed.
- A new name needs either a decision from what the post, its media or its adapter offers, or an entry with a record that gives the reason.
- `PostMedia.kt` also keeps the stricter rule of [0074](0074-media-quality-and-kind.md), which allows only two exact exceptions.

## Consequences

Moving a branch between files, or adding an import, edits the inventory too. That edit is the point where a reviewer sees that shared code learned another source's name.

## Applies to

- `scripts/check_architecture.py`: `shared_code_names_only_inventoried_sources`, `in_source_name_scope`
- `config/quality/source-name-inventory.json`: `count`, `adr`

## Guarded by

- `scripts/tests/test_check_architecture.py`: `test_reports_shared_code_that_names_a_source_more_often_than_listed_adr_0294`, `test_reports_an_inventory_count_above_what_the_file_names_adr_0294`, `test_reports_an_inventoried_file_that_is_gone_adr_0294`, `test_reports_an_inventory_entry_without_its_record_adr_0294`
- Left to prose: whether a record really explains its entry is for review. An entry names one record even when a file has two reasons: `PostMedia.kt` lists 0074, while its Gelbooru address repair comes from [0048](0048-provider-media-urls.md). Comparing a source's id with a string, or going through another module's helper that names a source, is not seen.
