# Lab Templates From the Server: Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** The lab panel's "+ add" form is built from field templates the server sends, so the copied field lists and labels in the front end go away.

**Architecture:** `LabSettings.View` gains `templates`, one rendered field list per kind, built from the existing `FieldSpec` lists. The React form reads them from the lab view and keeps only its per-keystroke required rules.

**Tech Stack:** Java 25, Spring MVC (Jackson 3), React + TypeScript, Vitest.

**Spec:** `docs/specs/2026-11-26-lab-templates-from-server-design.md`

**Ticket:** ITF-65. Each commit message carries `ITF-65` on its own line before the trailers.

**Branch:** `refactor/itf-65-lab-templates-from-server` off `main`, merged back locally with `--no-ff`.

## Global Constraints

- Templates exist for `ldap`, `database`, `rest`, `soap` and `folder`, in that order, and never for `command`.
- Template fields: the `FieldSpec` keys in order, the label rendered in the request's locale, `value: null`, `state: "not set"`, the secret flag, and `required` as for an empty form.
- No secret value appears in any template. There are none, because a template carries no values.
- The front end has no `ui.lab.field.*` keys left.
- Stage files by name.

## Review Focus

1. **Every response that carries the lab view** (GET, PUT save, DELETE, default-directory PUT) includes the templates. Otherwise "+ add" after a save loses its form. They all come from `LabSettings.read`, so adding the templates there covers them.
2. **Spanish labels** in the "+ add" form come from the server's `messages_es.properties`, not the front end's `es.json`.
3. **Folder access label:** the "+ add" form now says "Access (read, write or read-write)". The `/^Access/` lookups in the tests still match.
4. **Test fakes:** every fake lab response a Vitest test serves must carry templates. `labRoutes` fills them in whenever a test gives none, including the save and delete answers, so tests that never open "+ add" don't have to.

---

### Task 1: The server sends templates

**Files:**
- Modify: `idm-test-runner/src/main/java/com/idm/test/runner/ui/lab/LabSettings.java` (`View` ~289, `read` ~304, a `templates(Locale)` helper beside `required` ~570)
- Test: `idm-test-runner/src/test/java/com/idm/test/runner/ui/api/LabControllerTest.java`

**Interfaces:**
- Produces: JSON `templates: { ldap: Field[], database: Field[], rest: Field[], soap: Field[], folder: Field[] }`. `Field` has the same shape as a system's fields: `key, label, value, secret, state, required`.

- [ ] **Step 1: Write the failing tests** in `LabControllerTest`:
  - **`testTemplates`:** `lab(server, "lab")` on a fresh workspace.
    - `templates` has exactly the field names `ldap, database, rest, soap, folder`, in order.
    - `templates.rest` keys are, in order: `label, base-url, username, password, use-oauth, oauth-client-name, client-id, client-secret, token-uri, scope`.
    - The secret flag is set on `password` and `client-secret` only.
    - Every field has `value` null and `state` `"not set"`.
    - The required keys are `base-url` only.
    - The other kinds' required keys:
      - ldap: `url`;
      - database: `jdbc-url`;
      - soap: `url`;
      - folder: `path`.
    - `templates.ldap[1].label` is `"URL"` (copy the exact English value from `messages.properties`, key `runner.ui.lab.field.url`).
  - **`testTemplatesInSpanish`:** the same GET with `Accept-Language: es`. `templates.folder` label of `access` is `"Acceso (read, write o read-write)"`.
  - **`testTemplatesAfterSave`:** a PUT save response carries `templates`.

- [ ] **Step 2: Run them and check they fail**

  Run: `./mvnw test -pl idm-test-runner -am -Dtest='LabControllerTest#testTemplates*' -Dsurefire.failIfNoSpecifiedTests=false`

  Expected: FAIL, because `templates` is missing (a null node).

- [ ] **Step 3: Implement.**
  - `View(List<SystemView> systems, DefaultDirectory defaultDirectory, Map<String, List<Field>> templates)`.
  - `read` passes `templates(locale)`.
  - The helper builds a `LinkedHashMap`. For each `Kind`, it uses that kind's `FieldSpec` list (the same one `SystemRef.fields()` uses) to make `new Field(key, rendered label, null, secret, NOT_SET, required.contains(key))`.
    - `required` here means `required(<a SystemRef of that kind>, Map.of(), new boolean[2])`.
    - If `SystemRef` needs a name, use a placeholder name. That's fine: `required` reads only the kind.
  - Javadoc: what "+ add" shows for a new system.

- [ ] **Step 4: Run them and check they pass.** Same command. Expected: PASS.

- [ ] **Step 5: Commit** `feat(lab): send the add form's field templates with the lab view`, with `ITF-65`.

### Task 2: The form uses them

**Files:**
- Modify: `idm-test-runner/src/main/frontend/src/lab/types.ts`, `fieldTemplates.ts`, `SystemForm.tsx`, `LabPanel.tsx`, `src/i18n/en.json`, `src/i18n/es.json`
- Modify: `idm-test-runner/src/main/frontend/src/test/labServer.ts`
- Test: `idm-test-runner/src/main/frontend/src/lab/LabPanel.test.tsx`

**Interfaces:**
- Consumes: `templates` from Task 1.
- Produces:
  - `LabView.templates: Record<LabKind, LabField[]>`, with `LabKind = Exclude<LabSystem['kind'], 'command'>` exported from `types.ts`.
  - `templateFields(template: LabField[], kind: LabKind, valueOf: (key: string) => string): LabField[]`.

- [ ] **Step 1: Write the failing test** in `LabPanel.test.tsx`: `'+ add builds its form from the templates the server sent'`.
  - Start with a view whose `templates.ldap` has a field labelled `Server-sent URL`.
  - Open "+ add".
  - Assert `getByLabelText(/^Server-sent URL/)` exists, and that it is required.

- [ ] **Step 2: Run it and check it fails**

  Run (from `idm-test-runner/src/main/frontend`, with the Maven-downloaded Node on `PATH`): `npx vitest run src/lab/LabPanel.test.tsx`

  Expected: the new test FAILs, because the label is the front end's own "URL".

- [ ] **Step 3: Implement.**
  - **`types.ts`:** add `LabKind` and `templates`.
  - **`labServer.ts`:** export a `TEMPLATES` test fixture with today's field lists and English labels (the server's text). It is test data: the real lists now live only on the server. Every view and save/delete answer `labRoutes` serves gets `templates: TEMPLATES` when it lacks them. Type the test inputs as `Omit<LabView, 'templates'> & Partial<Pick<LabView, 'templates'>>`.
  - **`fieldTemplates.ts`:**
    - Delete `TEMPLATES`.
    - `templateFields` maps the given template, setting `required` from `requiredForNew`.
    - Add a comment on `requiredForNew`: it mirrors `LabSettings.required` for each keystroke, and the server checks again on save.
  - **`LabPanel.tsx`:** pass `view.templates` to `SystemForm`.
  - **`SystemForm.tsx`:** build from `templates[kind]`.
  - **`en.json` and `es.json`:** delete the 26 `ui.lab.field.*` keys.

- [ ] **Step 4: Run the front-end checks**

  Run: `npm test`, then `npm run build` (the build includes the type check).

  Expected: all Vitest tests PASS, and the type check and build succeed.

- [ ] **Step 5: No front-end field labels left**

  Run: `grep -rn 'ui\.lab\.field\.' idm-test-runner/src/main/frontend/src`

  Expected: no output.

- [ ] **Step 6: Run the runner's suite**

  Run: `./mvnw test -pl idm-test-runner -am`

  Expected: BUILD SUCCESS. This runs the front-end build and tests, then the Java tests.

- [ ] **Step 7: Commit** `refactor(lab): build the add form from the server's templates`, with `ITF-65`. Stage the changed files by name.
