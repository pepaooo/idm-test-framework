# Lab "+ add" form from the server's field lists (ITF-65)

Small change. Ticket: ITF-65.

## Why

The lab panel's "+ add" form (`src/lab/fieldTemplates.ts`) has its own copy of `LabSettings`'
`FieldSpec` lists: the keys, their order and the secret flags. It also has its own copy of the 26
field labels, as `ui.lab.field.*` in `en.json` and `es.json`. The server's copy is
`runner.ui.lab.field.*`. Nothing checks that the copies agree. They do today, except for one label:
the folder's "Access" is shorter in the front end than on the server.

## Goals

- `GET /api/lab` (and every response that returns the lab view) also returns a template per kind.
- A template is the kind's `FieldSpec` list, rendered like a configured system's fields:
  - the label in the request's language;
  - `value: null`, `state: "not set"`;
  - `required` as `LabSettings.required` decides it for an empty form.
- The "+ add" form is built from it. `TEMPLATES` and the 26 `ui.lab.field.*` front-end keys go.

## Non-goals

- `requiredForNew` stays in TypeScript. It reacts to each keystroke; for example, a password
  becomes required once a user is typed. The server checks again on save. It gets a comment
  saying it mirrors `LabSettings.required`.
- `OAUTH_KEYS`, `FOLDER_ACCESS`, `SYSTEM_NAME` and `newSystemId` stay. They are display rules and
  id shapes, not field lists. Note that `FieldSpec.oauth` is not the same set as `OAUTH_KEYS`.
- Commands: read-only, with no template.

## Approaches

- **A. A shared JSON fixture checked by a Java test and a Vitest test.** Keeps all three copies.
- **B. The server sends the templates in the lab view.** Chosen by Jose.
- **C. B plus a fixture for the required rules.** More machinery than about 20 lines of rules
  need.

## Design

1. **`LabSettings`:**
   - `View` gains `Map<String, List<Field>> templates`, keyed by `Kind.json()` for `ldap`,
     `database`, `rest`, `soap` and `folder`, in that order.
   - `required` runs on empty values with no scenario use. For SOAP, that makes the role service
     URL required, which matches `requiredForNew`.
   - A new system has no stored values, so no secret is involved.
2. **Front end:**
   - `LabView.templates: Record<Kind, LabField[]>`.
   - `LabPanel` passes the view's template for the chosen kind to `SystemForm`.
   - `templateFields(template, kind, valueOf)` takes the server's fields and only reapplies
     `requiredForNew`.
   - Delete `TEMPLATES` and the `ui.lab.field.*` keys from `en.json` and `es.json`.
3. **Visible change:** the "+ add" folder form's label becomes the server's "Access (read, write or
   read-write)", as on an existing folder's form.
4. **Tests:**
   - Java: the read view carries a template per kind, with the `FieldSpec` keys in order, secret
     flags, labels in en and es, null values and the empty-form required set.
   - Vitest: the "+ add" tests build their view with templates from a test fixture. They keep
     checking the required markers as values are typed.
   - A check that no `ui.lab.field.` key is left in the front-end sources or translations.

Left to the builder: the name of the test fixture, and whether `templateFields` keeps its name.
