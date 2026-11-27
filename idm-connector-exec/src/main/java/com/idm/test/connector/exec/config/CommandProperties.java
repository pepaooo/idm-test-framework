package com.idm.test.connector.exec.config;

import com.idm.test.connector.exec.client.CommandDefinition;
import com.idm.test.connector.exec.client.HostDefinition;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The registered commands ({@code idm.test.commands.<name>}). Example:
 * <pre>
 * idm:
 *   test:
 *     commands:
 *       driver-state:
 *         executable: /opt/novell/eDirectory/bin/dxcmd
 *         args: ["-user", "admin.sa.system", "-password", "${IDM_DXCMD_PASSWORD}", "-getstate", "{driver}"]
 *         params:
 *           driver: "[A-Za-z0-9 ._=,-]+"
 *         timeout: 30s
 * </pre>
 * Nothing here is checked at start-up: a definition that cannot run fails the step that uses it, naming
 * the problem. Whether a definition may run at all is decided by its approval on this machine.
 */
@ConfigurationProperties(prefix = "idm.test")
public class CommandProperties {

    private Map<String, CommandConfig> commands = new LinkedHashMap<>();
    private Map<String, HostConfig> hosts = new LinkedHashMap<>();

    public Map<String, HostConfig> getHosts() {
        return hosts;
    }

    public void setHosts(Map<String, HostConfig> hosts) {
        this.hosts = hosts;
    }

    public Map<String, CommandConfig> getCommands() {
        return commands;
    }

    public void setCommands(Map<String, CommandConfig> commands) {
        this.commands = commands;
    }

    /** One command. Only {@code executable} is required. */
    public static class CommandConfig {
        private String label;
        private String executable;
        private List<String> args = new ArrayList<>();
        private Map<String, String> params = new LinkedHashMap<>();
        private Map<String, String> env = new LinkedHashMap<>();
        private String workingDir;
        private Duration timeout;
        private DataSize maxOutput;
        private List<Integer> exitCodes = new ArrayList<>();
        private String encoding;
        private String host;

        public CommandDefinition toDefinition() {
            return new CommandDefinition(executable, args, params, env, workingDir, timeout,
                    maxOutput == null ? null : maxOutput.toBytes(), exitCodes, encoding, host);
        }

        public String getHost() {
            return host;
        }

        public void setHost(String host) {
            this.host = host;
        }

        public String getLabel() {
            return label;
        }

        public void setLabel(String label) {
            this.label = label;
        }

        public String getExecutable() {
            return executable;
        }

        public void setExecutable(String executable) {
            this.executable = executable;
        }

        public List<String> getArgs() {
            return args;
        }

        public void setArgs(List<String> args) {
            this.args = args;
        }

        public Map<String, String> getParams() {
            return params;
        }

        public void setParams(Map<String, String> params) {
            this.params = params;
        }

        public Map<String, String> getEnv() {
            return env;
        }

        public void setEnv(Map<String, String> env) {
            this.env = env;
        }

        public String getWorkingDir() {
            return workingDir;
        }

        public void setWorkingDir(String workingDir) {
            this.workingDir = workingDir;
        }

        public Duration getTimeout() {
            return timeout;
        }

        public void setTimeout(Duration timeout) {
            this.timeout = timeout;
        }

        public DataSize getMaxOutput() {
            return maxOutput;
        }

        public void setMaxOutput(DataSize maxOutput) {
            this.maxOutput = maxOutput;
        }

        public List<Integer> getExitCodes() {
            return exitCodes;
        }

        public void setExitCodes(List<Integer> exitCodes) {
            this.exitCodes = exitCodes;
        }

        public String getEncoding() {
            return encoding;
        }

        public void setEncoding(String encoding) {
            this.encoding = encoding;
        }
    }

    /**
     * The text fields of a command exactly as written, {@code ${NAME}} unresolved: bound with a binder
     * that resolves no placeholders, for the hash an approval holds.
     */
    public static class CommandText {
        private String executable;
        private List<String> args = new ArrayList<>();
        private Map<String, String> params = new LinkedHashMap<>();
        private Map<String, String> env = new LinkedHashMap<>();
        private String workingDir;
        private String host;

        public String getHost() {
            return host;
        }

        public void setHost(String host) {
            this.host = host;
        }

        public String getExecutable() {
            return executable;
        }

        public void setExecutable(String executable) {
            this.executable = executable;
        }

        public List<String> getArgs() {
            return args;
        }

        public void setArgs(List<String> args) {
            this.args = args;
        }

        public Map<String, String> getParams() {
            return params;
        }

        public void setParams(Map<String, String> params) {
            this.params = params;
        }

        public Map<String, String> getEnv() {
            return env;
        }

        public void setEnv(Map<String, String> env) {
            this.env = env;
        }

        public String getWorkingDir() {
            return workingDir;
        }

        public void setWorkingDir(String workingDir) {
            this.workingDir = workingDir;
        }
    }

    /** A host ({@code idm.test.hosts.<name>}, ADR 0009), as a run uses it: {@code ${NAME}} resolved. */
    public static class HostConfig {
        private String label;
        private String address;
        private Integer port;
        private String user;
        private String hostKey;
        private String password;
        private String privateKeyFile;
        private String privateKeyPassphrase;
        private Duration connectTimeout;

        public HostDefinition toDefinition() {
            return new HostDefinition(address, port, user, hostKey, password, privateKeyFile, privateKeyPassphrase,
                    connectTimeout);
        }

        public String getLabel() { return label; }
        public void setLabel(String label) { this.label = label; }
        public String getAddress() { return address; }
        public void setAddress(String address) { this.address = address; }
        public Integer getPort() { return port; }
        public void setPort(Integer port) { this.port = port; }
        public String getUser() { return user; }
        public void setUser(String user) { this.user = user; }
        public String getHostKey() { return hostKey; }
        public void setHostKey(String hostKey) { this.hostKey = hostKey; }
        public String getPassword() { return password; }
        public void setPassword(String password) { this.password = password; }
        public String getPrivateKeyFile() { return privateKeyFile; }
        public void setPrivateKeyFile(String privateKeyFile) { this.privateKeyFile = privateKeyFile; }
        public String getPrivateKeyPassphrase() { return privateKeyPassphrase; }
        public void setPrivateKeyPassphrase(String privateKeyPassphrase) { this.privateKeyPassphrase = privateKeyPassphrase; }
        public Duration getConnectTimeout() { return connectTimeout; }
        public void setConnectTimeout(Duration connectTimeout) { this.connectTimeout = connectTimeout; }

        /** Never shows the credentials. */
        @Override
        public String toString() {
            return "HostConfig[address=" + address + ", user=" + user + "]";
        }
    }

    /**
     * A host's fields exactly as written, {@code ${NAME}} unresolved and every value as text: bound without
     * resolving placeholders, for the approval hash and for the checks that what was approved is what
     * connects.
     */
    public static class HostText {
        private String address;
        private String port;
        private String user;
        private String hostKey;
        private String password;
        private String privateKeyFile;
        private String privateKeyPassphrase;
        private String connectTimeout;

        /** @return the fields that must be literal, by setting name, in the order the settings list them */
        public java.util.Map<String, String> literalFields() {
            java.util.Map<String, String> fields = new LinkedHashMap<>();
            fields.put("address", address);
            fields.put("port", port);
            fields.put("user", user);
            fields.put("host-key", hostKey);
            fields.put("connect-timeout", connectTimeout);
            return fields;
        }

        /** @return every field, by setting name */
        public java.util.Map<String, String> allFields() {
            java.util.Map<String, String> fields = literalFields();
            fields.put("password", password);
            fields.put("private-key-file", privateKeyFile);
            fields.put("private-key-passphrase", privateKeyPassphrase);
            return fields;
        }

        public String getAddress() { return address; }
        public void setAddress(String address) { this.address = address; }
        public String getPort() { return port; }
        public void setPort(String port) { this.port = port; }
        public String getUser() { return user; }
        public void setUser(String user) { this.user = user; }
        public String getHostKey() { return hostKey; }
        public void setHostKey(String hostKey) { this.hostKey = hostKey; }
        public String getPassword() { return password; }
        public void setPassword(String password) { this.password = password; }
        public String getPrivateKeyFile() { return privateKeyFile; }
        public void setPrivateKeyFile(String privateKeyFile) { this.privateKeyFile = privateKeyFile; }
        public String getPrivateKeyPassphrase() { return privateKeyPassphrase; }
        public void setPrivateKeyPassphrase(String privateKeyPassphrase) { this.privateKeyPassphrase = privateKeyPassphrase; }
        public String getConnectTimeout() { return connectTimeout; }
        public void setConnectTimeout(String connectTimeout) { this.connectTimeout = connectTimeout; }
    }
}
