# Functions

This folder holds the workspace's own JavaScript functions, shared by every scenario.

- Put library files here as `*.js`; sub-folders are allowed. Each top-level `function name(...) { }` is a
  function scenarios can call. Files load sorted by their path; two files may not declare the same name.
- A scenario calls a function in an expression, `"js:{ loginName(user.firstName, user.lastName) }"`, or with
  the `function.call` step.
- `lib/` holds JARs (`*.jar`) that functions may use. Their classes, and the Java classes listed in
  `idm.test.functions.java-classes`, are what a function may reach.

A function that only computes runs anywhere, like any expression. A function that uses Java, `settings` or a
JAR, and every `function.call`, runs as trusted code, only once the library is approved on this machine for the
profile:

    idmtest functions list --profile lab
    idmtest functions approve --profile lab

The approval covers every file here, every JAR in `lib/`, the allow-list and `idm.test.functions.settings` as
written. Any change needs a new approval.

Settings for the functions' own connections go in the profile, a secret by reference to `secrets.env`:

    idm:
      test:
        functions:
          timeout: 60s
          settings:
            idgenUrl: https://idgen.example.test
            idgenPassword: ${IDGEN_PASSWORD}
