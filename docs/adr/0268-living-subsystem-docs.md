# 0268. Each subsystem has a short living doc that links every record behind its rules

Status: Accepted

## Context

The records in `docs/adr/` hold one decision each, with its measurements, rejected options and guards. With more
than 270 of them and no index, a reader about to change an area could not tell which records govern it, or what
the area's rules add up to today, without reading dozens. Code cannot point at the records (comments are banned), so
nothing led from a file to the rules around it. A hand-kept prose overview would drift: nothing would notice a
renamed symbol, a new record it fails to mention, or a superseded record it still cites.

## Decision

- `docs/subsystems/` holds one doc per subsystem, listed in its `README.md`. Each states how the subsystem works
  today, one or two lines per rule with no history, under fixed sections (`HEADINGS`), in at most `MAX_LINES`
  lines. Why a rule exists stays in the record the line links.
- Every live record is linked from at least one doc, beside the rule it supports, with its number as the link
  text; a doc never links a superseded record. Every line under "Invariants" links a record.
- Each doc ends with a "Code map" in the grammar of a record's "Applies to", checked by the same code
  (`applies_to_problems`), and every module in `settings.gradle.kts` appears in some code map.
- Backticks mean "this exists": outside the code map, a backticked name is an existing path or is made of
  identifiers the code map pins.
- `scripts/check_subsystems.py` enforces all of this with the other policy checks (`subsystem_docs`). With
  `--base`, it also prints notes that never fail, naming the docs whose mapped code or linked records the change
  edits (`touched`), so the author rereads the lines the change may have made untrue.

## Consequences

A reader starts from one doc per area and reaches every record behind it. A change that adds a record also adds
one link to the doc whose rule it supports, and a rename that breaks a code map line fails until the line is fixed,
as it already does for a record. Two changes that add records to one doc conflict only when they edit the same
line. The check proves each line points at real code and a live record, not that the line still says what the
record says; the push notes and the review of the change cover that. A subsystem that outgrows the line cap moves
detail into its records or splits into two docs.

Rejected: a table of records in `docs/adr/README.md` (it lists titles but states no rule, and every new record
edits one shared file); merging related records (tests and other records cite them by number and file); a
generated overview (it can list what code exists but not which rules a change must keep).

## Applies to

- `scripts/check_subsystems.py`: `HEADINGS`, `MAX_LINES`, `check`, `shape_problems`, `link_problems`,
  `code_map_problems`, `backtick_problems`, `module_problems`, `index_problems`, `notes`
- `scripts/check_adrs.py`: `applies_to_problems`, `touched`
- `scripts/policy_checks.sh`: `subsystem_docs`, `policy_violations`
- `scripts/release_gate.py`: `affects_checks`

## Guarded by

- `scripts/tests/test_check_subsystems.py`: `test_a_complete_doc_passes_adr_0268`, `test_live_record_linked_by_no_doc_fails_adr_0268`, `test_superseded_record_link_fails_adr_0268`, `test_link_to_a_non_record_fails_adr_0268`, `test_link_text_must_be_the_number_adr_0268`, `test_invariant_without_a_record_fails_adr_0268`, `test_missing_code_map_path_and_symbol_fail_adr_0268`, `test_moved_code_map_path_names_its_new_place_adr_0268`, `test_code_map_without_paths_fails_adr_0268`, `test_unverifiable_backtick_fails_adr_0268`, `test_unmapped_module_fails_adr_0268`, `test_sections_must_be_complete_and_in_order_adr_0268`, `test_doc_over_the_line_cap_fails_adr_0268`, `test_readme_must_link_every_doc_adr_0268`, `test_notes_name_docs_mapping_edited_code_adr_0268`, `test_notes_name_docs_linking_an_edited_record_adr_0268`, `test_policy_checks_run_the_subsystem_check_adr_0268`
- `scripts/tests/test_release_gate.py`: `test_subsystem_docs_change_the_key_adr_0268`
