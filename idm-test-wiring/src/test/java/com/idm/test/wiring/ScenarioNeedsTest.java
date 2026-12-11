package com.idm.test.wiring;

import com.idm.test.engine.ScenarioLoader;
import com.idm.test.engine.model.Scenario;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("ScenarioNeeds")
class ScenarioNeedsTest {

    private static ScenarioNeeds needs(String yaml) {
        return ScenarioNeeds.of(List.of(scenario(yaml)));
    }

    private static Scenario scenario(String yaml) {
        return ScenarioLoader.load(new ByteArrayInputStream(yaml.getBytes(StandardCharsets.UTF_8)), "t.yaml");
    }

    @Test
    @DisplayName("Each step family sets its own need, and nothing else")
    void testEachFamily() {
        ScenarioNeeds ldap = needs("""
                name: l
                steps:
                  - ldap.delete:
                      dn: cn=x,ou=users
                """);
        assertThat(ldap).isEqualTo(new ScenarioNeeds(Set.of(ScenarioNeeds.DEFAULT_DIRECTORY), Set.of(), false, false, Set.of()));

        ScenarioNeeds all = needs("""
                name: all
                steps:
                  - db.execute:
                      database: workday
                      statement: DELETE FROM t
                  - db.verify:
                      database: sap
                      query: SELECT 1
                      expect: { rowCount: 1 }
                  - roles.grant:
                      user: cn=u
                      roles: [cn=r]
                  - resources.grant:
                      user: cn=u
                      resource: cn=res
                  - rest.request:
                      target: idm
                      method: GET
                      path: /x
                  - http.request:
                      target: roleservice
                      method: POST
                      path: /y
                """);
        assertThat(all.ldap()).isFalse();
        assertThat(all.databases()).containsExactly("sap", "workday");
        assertThat(all.roles()).isTrue();
        assertThat(all.resources()).isTrue();
        assertThat(all.soap()).isTrue();
        assertThat(all.restTargets()).containsExactly("idm", "roleservice");
    }

    @Test
    @DisplayName("Entries only in cleanup count")
    void testCleanupCounts() {
        ScenarioNeeds needs = needs("""
                name: c
                steps:
                  - set:
                      x: 1
                cleanup:
                  - db.execute:
                      database: sap
                      statement: DELETE FROM t
                  - resources.revoke:
                      user: cn=u
                      resource: cn=res
                """);
        assertThat(needs.databases()).containsExactly("sap");
        assertThat(needs.resources()).isTrue();
        assertThat(needs.roles()).isFalse();
    }

    @Test
    @DisplayName("Run-time names and nulls are skipped; non-strings are converted")
    void testLiteralRules() {
        ScenarioNeeds needs = needs("""
                name: r
                fixtures:
                  cfg:
                    values: { db: sap }
                steps:
                  - db.verify:
                      database: "${cfg.db}"
                      query: SELECT 1
                      expect: { rowCount: 1 }
                  - db.verify:
                      database: 1
                      query: SELECT 1
                      expect: { rowCount: 1 }
                  - rest.request:
                      method: GET
                      path: /x
                """);
        assertThat(needs.databases()).containsExactly("1");
        assertThat(needs.restTargets()).isEmpty();
    }

    @Test
    @DisplayName("A scenario with only set: needs nothing")
    void testNothing() {
        assertThat(needs("""
                name: n
                steps:
                  - set:
                      x: 1
                """)).isEqualTo(new ScenarioNeeds(Set.of(), Set.of(), false, false, Set.of()));
    }

    @Test
    @DisplayName("http.verify contributes its target to the REST targets")
    void testHttpVerifyTarget() {
        assertThat(needs("""
                name: v
                steps:
                  - http.verify:
                      target: roleservice
                      method: GET
                      path: /x
                      check: "js:{ true }"
                """).restTargets()).containsExactly("roleservice");
    }

    @Test
    @DisplayName("ldap.* steps record their directory, or the default marker when they name none; ${…} names are skipped")
    void testDirectories() {
        ScenarioNeeds needs = needs("""
                name: d
                steps:
                  - ldap.create:
                      directory: ad
                      dn: cn=x,ou=users
                  - ldap.verify:
                      dn: cn=x,ou=users
                      exists: true
                  - ldap.verify:
                      directory: "${dir}"
                      dn: cn=x,ou=users
                      exists: true
                cleanup:
                  - ldap.delete:
                      directory: edir
                      dn: cn=x,ou=users
                """);

        assertThat(needs.directories()).containsExactly(ScenarioNeeds.DEFAULT_DIRECTORY, "ad", "edir");
        assertThat(needs.ldap()).isTrue();
    }

    @Test
    @DisplayName("A name known only at run time, or a missing db/rest name, leaves its kind unresolved")
    void testUnresolvedKinds() {
        Scenario dynamic = scenario("""
                name: n
                steps:
                  - ldap.verify:
                      directory: ${which}
                      dn: cn=a
                      exists: true
                  - db.execute:
                      statement: DELETE FROM t
                cleanup:
                  - rest.request:
                      target: ${target}
                      method: GET
                      path: /x
                """);
        Scenario literal = scenario("""
                name: n
                steps:
                  - ldap.verify:
                      dn: cn=a
                      exists: true
                  - db.execute:
                      database: hr
                      statement: DELETE FROM t
                  - roles.grant:
                      user: cn=a
                      role: cn=r
                """);

        assertThat(ScenarioNeeds.unresolvedKinds(List.of(dynamic)))
                .containsExactly(ScenarioNeeds.DB, ScenarioNeeds.LDAP, ScenarioNeeds.REST);
        assertThat(ScenarioNeeds.unresolvedKinds(List.of(literal))).isEmpty();
    }

    @Test
    @DisplayName("Should collect the folders file.verify reads and file.write and file.delete write, cleanup included")
    void testFolders() {
        ScenarioNeeds needs = needs("""
                name: n
                steps:
                  - file.write:
                      folder: hr-in
                      file: a.csv
                      rows: [{ id: E1 }]
                  - file.verify:
                      folder: hr-out
                      file: "*.csv"
                      expect: { rowCount: 1 }
                  - file.verify:
                      folder: shared
                      file: a.csv
                      expect: { rowCount: 1 }
                  - file.verify:
                      folder: ${dynamic}
                      file: a.csv
                      expect: { rowCount: 1 }
                cleanup:
                  - file.delete:
                      folder: shared
                      file: a.csv
                """);

        assertThat(needs.readFolders()).containsExactly("hr-out", "shared");
        assertThat(needs.writeFolders()).containsExactly("hr-in", "shared");
        assertThat(needs.folders()).containsExactly("hr-in", "hr-out", "shared");
        assertThat(needs.databases()).isEmpty();
        assertThat(needs.ldap()).isFalse();
        assertThat(ScenarioNeeds.unresolvedKinds(List.of(scenario("""
                name: n
                steps:
                  - file.delete:
                      folder: ${dynamic}
                      file: a.csv
                """)))).containsExactly(ScenarioNeeds.FILE);
    }

    @Test
    @DisplayName("Should collect the commands exec.run and exec.verify use, cleanup included")
    void testCommands() {
        ScenarioNeeds needs = needs("""
                name: n
                steps:
                  - exec.run:
                      command: driver-start
                  - exec.verify:
                      command: driver-state
                      expect: { exitCode: 0 }
                  - exec.run:
                      command: ${dynamic}
                cleanup:
                  - exec.run:
                      command: driver-stop
                """);

        assertThat(needs.commands()).containsExactly("driver-start", "driver-state", "driver-stop");
        assertThat(needs.folders()).isEmpty();
        assertThat(ScenarioNeeds.unresolvedKinds(List.of(scenario("""
                name: n
                steps:
                  - exec.run:
                      command: ${dynamic}
                """)))).containsExactly(ScenarioNeeds.EXEC);
    }

    @Test
    @DisplayName("password: and login: mark a directory as receiving passwords; password: and enabled: as AD-only (ITF-33)")
    void testAccountParameters() {
        ScenarioNeeds needs = needs("""
                name: ad
                steps:
                  - ldap.create:
                      directory: ad
                      dn: cn=x
                      password: abcd-1234
                  - ldap.verify:
                      directory: edir
                      dn: cn=x
                      login: { password: abcd-1234 }
                  - ldap.update:
                      dn: cn=x
                      enabled: false
                  - ldap.update:
                      directory: "${dir}"
                      dn: cn=x
                      enabled: true
                  - ldap.verify:
                      directory: plain
                      dn: cn=x
                      expect: { sn: X }
                """);

        assertThat(needs.passwordDirectories()).containsExactly("ad", "edir");
        assertThat(needs.adOnlyDirectories()).containsExactly(ScenarioNeeds.DEFAULT_DIRECTORY, "ad");
        assertThat(needs.directories()).contains("plain");
    }

    @Test
    @DisplayName("Named password policies and literal encrypt() key names are needs (ITF-78)")
    void testPoliciesAndEncryptionKeys() {
        ScenarioNeeds needs = needs("""
                name: k
                fixtures:
                  user:
                    generate: random-user
                    password: { policy: usermgmt }
                  other:
                    generate: random-user
                    password: { length: 12 }
                steps:
                  - rest.request:
                      target: api
                      method: POST
                      path: /users
                      body:
                        password: "js:{ encrypt('usermgmt', user.password) }"
                        nested: ['js:{ encrypt("other", other.password) }']
                cleanup:
                  - rest.request: { target: api, method: DELETE, path: "js:{ encrypt( 'third' , 'x') }" }
                """);

        assertThat(needs.passwordPolicies()).containsExactly("usermgmt");
        assertThat(needs.encryptionKeys()).containsExactly("other", "third", "usermgmt");
    }
}
