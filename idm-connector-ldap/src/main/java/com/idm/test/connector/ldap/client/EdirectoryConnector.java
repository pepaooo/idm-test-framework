package com.idm.test.connector.ldap.client;

import com.idm.test.connector.ldap.model.LdapUser;
import com.idm.test.core.model.ErrorType;
import com.idm.test.core.model.OperationResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ldap.core.AttributesMapper;
import org.springframework.ldap.core.DirContextAdapter;
import org.springframework.ldap.core.DirContextOperations;
import org.springframework.ldap.core.LdapTemplate;
import org.springframework.ldap.core.support.AbstractContextMapper;
import org.springframework.ldap.query.LdapQuery;
import org.springframework.ldap.support.LdapNameBuilder;

import javax.naming.Name;
import javax.naming.NamingEnumeration;
import javax.naming.NamingException;
import javax.naming.directory.Attribute;
import javax.naming.directory.Attributes;
import javax.naming.directory.BasicAttribute;
import javax.naming.directory.BasicAttributes;
import javax.naming.directory.DirContext;
import javax.naming.directory.ModificationItem;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

import static org.springframework.ldap.query.LdapQueryBuilder.query;

/**
 * eDirectory/LDAP connector using Spring LDAP.
 * Provides simple CRUD operations - no workflow logic.
 * <p>
 * Features:
 * - Create, read, update, delete LDAP entries
 * - Verify attributes match expected values
 * - Search LDAP directory
 * - Check if entry exists
 * <p>
 * Built per directory by {@code LdapConfiguration}; see {@link LdapDirectories}.
 */
public class EdirectoryConnector {

    private static final Logger log = LoggerFactory.getLogger(EdirectoryConnector.class);

    private final LdapTemplate ldapTemplate;
    private final DirectorySettings settings;

    public EdirectoryConnector(LdapTemplate ldapTemplate) {
        this(ldapTemplate, DirectorySettings.plain());
    }

    public EdirectoryConnector(LdapTemplate ldapTemplate, DirectorySettings settings) {
        this.ldapTemplate = ldapTemplate;
        this.settings = settings == null ? DirectorySettings.plain() : settings;
    }

    /** The directory's type, URL and base. */
    public DirectorySettings settings() {
        return settings;
    }

    /**
     * The kind of a failed directory call: a directory that could not be reached (refused, closed,
     * unknown host) is {@link ErrorType#NETWORK_ERROR}, one that did not answer in time
     * {@link ErrorType#TIMEOUT}, a rejected bind {@link ErrorType#AUTHENTICATION_ERROR}; anything
     * the directory itself answered is {@link ErrorType#LDAP_ERROR}.
     */
    static ErrorType errorType(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof java.net.SocketTimeoutException) {
                return ErrorType.TIMEOUT;
            }
        }
        for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof org.springframework.ldap.AuthenticationException
                    || t instanceof javax.naming.AuthenticationException) {
                return ErrorType.AUTHENTICATION_ERROR;
            }
            if (t instanceof org.springframework.ldap.CommunicationException
                    || t instanceof javax.naming.CommunicationException
                    || t instanceof javax.naming.ServiceUnavailableException
                    || t instanceof java.net.ConnectException
                    || t instanceof java.net.UnknownHostException) {
                return ErrorType.NETWORK_ERROR;
            }
        }
        return ErrorType.LDAP_ERROR;
    }

    private static final String[] DEFAULT_OBJECT_CLASSES = {"top", "person", "organizationalPerson", "inetOrgPerson"};

    /** The object classes to write: the author's (one or a list), else the inetOrgPerson chain. */
    static String[] objectClasses(Object requested) {
        if (requested == null) {
            return DEFAULT_OBJECT_CLASSES.clone();
        }
        List<String> classes = requested instanceof Collection<?> values
                ? values.stream().map(String::valueOf).toList()
                : List.of(String.valueOf(requested));
        boolean hasNull = requested instanceof Collection<?> values && values.stream().anyMatch(Objects::isNull);
        if (hasNull || classes.isEmpty() || classes.stream().anyMatch(String::isBlank)) {
            throw new IllegalArgumentException("objectClass must name at least one object class, with no blank values");
        }
        return classes.toArray(String[]::new);
    }

    /** Removes every entry whose name equals {@code name} ignoring case (LDAP names are case-insensitive), returning the last value. */
    private static Object removeIgnoringCase(Map<String, Object> attributes, String name) {
        Object found = null;
        for (Iterator<Map.Entry<String, Object>> it = attributes.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<String, Object> entry = it.next();
            if (entry.getKey().equalsIgnoreCase(name)) {
                found = entry.getValue();
                it.remove();
            }
        }
        return found;
    }

    /**
     * Creates a new user in LDAP.
     *
     * @param user the user to create
     * @return operation result indicating success or failure
     */
    public OperationResult<LdapUser> create(LdapUser user) {
        return create(user, null, null);
    }

    /**
     * Creates {@code user} as {@link #create(LdapUser)} does, in the same add request also writing
     * AD's {@code unicodePwd} from {@code adPassword} and {@code userAccountControl} from
     * {@code accountControl}, each when not null (ITF-33). When a password is sent, a failure never
     * carries it: AD's policy refusal becomes {@link LdapProblem.Kind#PASSWORD_REFUSED} with AD's
     * reason, anything else the directory's text with the password replaced, and the result's
     * throwable has no cause that could quote it.
     */
    public OperationResult<LdapUser> create(LdapUser user, String adPassword, Integer accountControl) {
        log.debug("Creating LDAP user: {}", user.getDn());

        try {
            // Use relative DN - Spring LDAP will append the base DN automatically
            String relativeDn = getRelativeDn(user.getDn());
            Name dn = LdapNameBuilder.newInstance(relativeDn).build();

            DirContextAdapter context = new DirContextAdapter(dn);

            // Set required attributes
            if (user.getCn() != null) {
                context.setAttributeValue("cn", user.getCn());
            }
            if (user.getSn() != null) {
                context.setAttributeValue("sn", user.getSn());
            }

            // Object classes: the author's, when the attributes name them, else the inetOrgPerson chain
            Map<String, Object> custom = new LinkedHashMap<>(user.getCustomAttributes());
            context.setAttributeValues("objectClass", objectClasses(removeIgnoringCase(custom, "objectClass")));

            // Set optional attributes
            setAttributeIfNotNull(context, "givenName", user.getGivenName());
            setAttributeIfNotNull(context, "mail", user.getMail());
            setAttributeIfNotNull(context, "uid", user.getUid());
            setAttributeIfNotNull(context, "userPassword", user.getUserPassword());
            setAttributeIfNotNull(context, "telephoneNumber", user.getTelephoneNumber());
            setAttributeIfNotNull(context, "title", user.getTitle());
            setAttributeIfNotNull(context, "ou", user.getOu());
            setAttributeIfNotNull(context, "description", user.getDescription());

            // Set custom attributes; a collection is one attribute with several values
            for (Map.Entry<String, Object> entry : custom.entrySet()) {
                if (entry.getValue() instanceof Collection<?> values) {
                    context.setAttributeValues(entry.getKey(), values.toArray());
                } else {
                    context.setAttributeValue(entry.getKey(), entry.getValue());
                }
            }

            if (adPassword != null) {
                context.setAttributeValue(AdPassword.ATTRIBUTE, AdPassword.encode(adPassword));
            }
            if (accountControl != null) {
                context.setAttributeValue(AccountControl.ATTRIBUTE, String.valueOf(accountControl));
            }

            ldapTemplate.bind(context);

            log.info("LDAP user created successfully: {}", user.getDn());

            return OperationResult.<LdapUser>builder()
                    .success(true)
                    .data(user)
                    .message("User created successfully")
                    .build();

        } catch (Exception e) {
            Throwable failure = adPassword == null ? e : passwordFailure(e, adPassword, LdapProblem.Kind.CREATE_FAILED);
            String message = createProblem(failure).english();
            log.error("Failed to create LDAP user '{}': {}", user.getDn(), message);
            return OperationResult.<LdapUser>builder()
                    .success(false)
                    .message(message)
                    .errorType(errorType(e))
                    .throwable(failure)
                    .build();
        }
    }

    /**
     * Reads a user from LDAP by DN.
     *
     * @param dn the distinguished name
     * @return operation result containing the user or error
     */
    public OperationResult<LdapUser> read(String dn) {
        log.debug("Reading LDAP user: {}", dn);

        try {
            Name name = LdapNameBuilder.newInstance(dn).build();

            LdapUser user = ldapTemplate.lookup(name, new UserContextMapper());

            if (user == null) {
                log.warn("LDAP user not found: {}", dn);
                return OperationResult.<LdapUser>builder()
                        .success(false)
                        .message("User not found: " + dn)
                        .errorType(ErrorType.NOT_FOUND)
                        .build();
            }

            log.debug("LDAP user read successfully: {}", dn);

            return OperationResult.<LdapUser>builder()
                    .success(true)
                    .data(user)
                    .message("User read successfully")
                    .build();

        } catch (org.springframework.ldap.NameNotFoundException e) {
            log.warn("LDAP user not found: {}", dn);
            return OperationResult.<LdapUser>builder()
                    .success(false)
                    .message("User not found: " + dn)
                    .errorType(ErrorType.NOT_FOUND)
                    .throwable(e)
                    .build();
        } catch (Exception e) {
            log.error("Failed to read LDAP user '{}': {}", dn, e.getMessage());
            return OperationResult.<LdapUser>builder()
                    .success(false)
                    .message("Failed to read user: " + e.getMessage())
                    .errorType(errorType(e))
                    .throwable(e)
                    .build();
        }
    }

    /**
     * Reads every attribute of an entry, with all its values.
     * <p>
     * Unlike {@link #read}, nothing collapses to a first value: a single value is a scalar and
     * several are a list, for the ten names {@link LdapUser} types as well. Keys keep the
     * directory's spelling but are looked up ignoring case, as LDAP names are.
     * {@code userPassword} is never returned (see {@link #EXCLUDED_ATTRIBUTE}).
     *
     * @param dn the distinguished name
     * @return operation result containing the attributes or error
     */
    public OperationResult<Map<String, Object>> readAttributes(String dn) {
        log.debug("Reading LDAP attributes: {}", dn);

        try {
            Name name = LdapNameBuilder.newInstance(dn).build();

            Map<String, Object> attributes = ldapTemplate.lookup(name,
                    (AttributesMapper<Map<String, Object>>) EdirectoryConnector::attributeMap);

            return OperationResult.<Map<String, Object>>builder()
                    .success(true)
                    .data(attributes)
                    .message("Attributes read successfully")
                    .build();

        } catch (org.springframework.ldap.NameNotFoundException e) {
            log.warn("LDAP entry not found: {}", dn);
            return OperationResult.<Map<String, Object>>builder()
                    .success(false)
                    .message(readAttributesProblem(dn, e).english())
                    .errorType(ErrorType.NOT_FOUND)
                    .throwable(e)
                    .build();
        } catch (Exception e) {
            log.error("Failed to read LDAP attributes '{}': {}", dn, e.getMessage());
            return OperationResult.<Map<String, Object>>builder()
                    .success(false)
                    .message(readAttributesProblem(dn, e).english())
                    .errorType(errorType(e))
                    .throwable(e)
                    .build();
        }
    }

    private static Map<String, Object> attributeMap(Attributes attributes) throws NamingException {
        Map<String, Object> result = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        NamingEnumeration<? extends Attribute> all = attributes.getAll();
        while (all.hasMore()) {
            Attribute attribute = all.next();
            if (!excluded(attribute.getID())) {
                result.put(attribute.getID(), valueOf(attribute));
            }
        }
        return result;
    }

    /**
     * A single-valued attribute reads as its scalar value; a multi-valued one as a list
     * of every value, so nothing is silently dropped.
     */
    private static Object valueOf(Attribute attribute) throws NamingException {
        if (attribute.size() == 1) {
            return attribute.get();
        }
        List<Object> values = new java.util.ArrayList<>(attribute.size());
        for (int i = 0; i < attribute.size(); i++) {
            values.add(attribute.get(i));
        }
        return values;
    }

    /**
     * Updates attributes in one modify request. A plain value or list replaces the attribute (an
     * empty list removes it); a {@code { add: …, remove: … }} map adds or removes those values and
     * leaves the others. The directory applies the request entirely or not at all. When it refuses
     * because a value to add exists or a value to remove does not, the message says which.
     *
     * @param dn the distinguished name
     * @param attributes map of attribute names to new values or add/remove changes
     * @return operation result indicating success or failure
     */
    public OperationResult<Void> update(String dn, Map<String, Object> attributes) {
        return update(dn, attributes, null);
    }

    /**
     * As {@link #update(String, Map)}, also replacing AD's {@code unicodePwd} with
     * {@code adPassword} in the same modify request when it is not null: the administrator reset
     * (ITF-33). A failure never carries the password (see {@link #create(LdapUser, String, Integer)}).
     */
    public OperationResult<Void> update(String dn, Map<String, Object> attributes, String adPassword) {
        log.debug("Updating LDAP user: {}", dn);

        try {
            Name name = LdapNameBuilder.newInstance(dn).build();

            List<ModificationItem> mods = new ArrayList<>();
            for (Map.Entry<String, Object> entry : attributes.entrySet()) {
                if (entry.getValue() instanceof Map<?, ?> change) {
                    if (change.containsKey(LdapValueChanges.ADD)) {
                        mods.add(new ModificationItem(DirContext.ADD_ATTRIBUTE,
                                attributeOf(entry.getKey(), change.get(LdapValueChanges.ADD))));
                    }
                    if (change.containsKey(LdapValueChanges.REMOVE)) {
                        mods.add(new ModificationItem(DirContext.REMOVE_ATTRIBUTE,
                                attributeOf(entry.getKey(), change.get(LdapValueChanges.REMOVE))));
                    }
                } else {
                    mods.add(new ModificationItem(DirContext.REPLACE_ATTRIBUTE,
                            attributeOf(entry.getKey(), entry.getValue())));
                }
            }

            if (adPassword != null) {
                mods.add(new ModificationItem(DirContext.REPLACE_ATTRIBUTE,
                        new BasicAttribute(AdPassword.ATTRIBUTE, AdPassword.encode(adPassword))));
            }

            ldapTemplate.modifyAttributes(name, mods.toArray(new ModificationItem[0]));

            log.info("LDAP user updated successfully: {}", dn);

            return OperationResult.<Void>builder()
                    .success(true)
                    .message("User updated successfully")
                    .build();

        } catch (Exception e) {
            if (adPassword != null) {
                // With a password in the request, no refusal is explained from the entry, and no
                // directory text is passed on without the password taken out.
                // With a secret-named attribute in the same request, only AD's policy reason is
                // passed on: the directory's other texts may quote that attribute's value.
                Throwable failure = passwordFailure(e, adPassword, LdapProblem.Kind.UPDATE_FAILED);
                if (touchesSecret(attributes) && failure instanceof PasswordRequestException carried
                        && carried.problem().kind() != LdapProblem.Kind.PASSWORD_REFUSED) {
                    failure = new PasswordRequestException(LdapProblem.of(LdapProblem.Kind.UPDATE_REFUSED_REQUEST),
                            carried.errorType());
                }
                String message = updateProblem(attributes, failure).english();
                log.error("Failed to update LDAP user '{}': {}", dn, message);
                return OperationResult.<Void>builder()
                        .success(false)
                        .message(message)
                        .errorType(errorType(e))
                        .throwable(failure)
                        .build();
            }
            if (e instanceof org.springframework.ldap.AttributeInUseException) {
                return refused(dn, attributes, LdapValueChanges.ADD, e);
            }
            if (e instanceof org.springframework.ldap.NoSuchAttributeException) {
                return refused(dn, attributes, LdapValueChanges.REMOVE, e);
            }
            String detail = touchesSecret(attributes) ? "the directory refused the request" : e.getMessage();
            log.error("Failed to update LDAP user '{}': {}", dn, detail);
            return OperationResult.<Void>builder()
                    .success(false)
                    .message(updateProblem(attributes, e).english())
                    .errorType(errorType(e))
                    .throwable(e)
                    .build();
        }
    }

    /** A collection is several values (an empty one, none); anything else is one value. */
    private static Attribute attributeOf(String name, Object value) {
        if (value instanceof Collection<?> values) {
            Attribute attribute = new BasicAttribute(name);
            values.forEach(attribute::add);
            return attribute;
        }
        return new BasicAttribute(name, value);
    }

    /**
     * The directory refused an add of an existing value (LDAP 20) or a remove of a missing one
     * (LDAP 16). The entry is read once, only here, to say which values; when that is not
     * possible, the directory's own message stands. Values of secret-named attributes are never
     * quoted, and the directory's message (which may quote them) is not used when such an
     * attribute is part of an add/remove change.
     */
    private OperationResult<Void> refused(String dn, Map<String, Object> attributes, String key, Exception e) {
        LdapProblem problem = refusedProblem(dn, attributes, key, e);
        String message = problem.english();
        log.error("Failed to update LDAP user '{}': {}", dn, message);
        return OperationResult.<Void>builder()
                .success(false)
                .message(message)
                .errorType(errorType(e))
                // Keeps the explanation, computed from the one read above, so updateProblem never reads again.
                .throwable(new RefusedUpdateException(problem, e))
                .build();
    }

    /**
     * The directory refused an add or remove. Carries the problem {@link #update} worked out (with
     * the one read it made), its message that problem's English; the directory's exception is the cause.
     */
    static final class RefusedUpdateException extends RuntimeException {

        private final transient LdapProblem problem;

        private RefusedUpdateException(LdapProblem problem, Throwable cause) {
            super(problem.english(), cause);
            this.problem = problem;
        }

        LdapProblem problem() {
            return problem;
        }
    }

    private static boolean touchesSecret(Map<String, Object> attributes) {
        return attributes.entrySet().stream()
                .anyMatch(entry -> SecretNames.isSecret(entry.getKey()));
    }

    private LdapProblem refusedProblem(String dn, Map<String, Object> attributes, String key, Throwable e) {
        LdapProblem explanation = explain(dn, attributes, key);
        if (explanation != null) {
            return explanation;
        }
        if (touchesSecret(attributes)) {
            return LdapProblem.of(LdapProblem.Kind.UPDATE_REFUSED_CHANGE,
                    LdapValueChanges.ADD.equals(key) ? "LDAP 20" : "LDAP 16");
        }
        return LdapProblem.of(LdapProblem.Kind.UPDATE_FAILED, e.getMessage());
    }

    private LdapProblem explain(String dn, Map<String, Object> attributes, String key) {
        OperationResult<Map<String, Object>> read = readAttributes(dn);
        Map<String, Object> actual = read.isSuccess() ? read.getData().orElse(null) : null;
        List<Object> reasons = new ArrayList<>();
        attributes.forEach((attribute, value) -> {
            if (value instanceof Map<?, ?> change && change.containsKey(key)) {
                if (SecretNames.isSecret(attribute)) {
                    reasons.add(LdapValueChanges.secretReasonProblem(key, attribute));
                } else if (actual != null) {
                    List<Object> offending = LdapValueChanges.offending(key, change.get(key), actual.get(attribute));
                    if (!offending.isEmpty()) {
                        reasons.add(LdapValueChanges.reasonProblem(key, attribute, offending));
                    }
                }
            }
        });
        if (reasons.isEmpty()) {
            return null;
        }
        return reasons.size() == 1 ? (LdapProblem) reasons.get(0) : new LdapProblem(LdapProblem.Kind.REFUSED_ALL, reasons);
    }

    /**
     * Why {@link #create} failed with {@code e}, structured: its failure message is this
     * problem's {@link LdapProblem#english()}. Lets a caller word the failure in another language.
     */
    public static LdapProblem createProblem(Throwable e) {
        if (e instanceof PasswordRequestException carried) {
            return carried.problem();
        }
        return LdapProblem.of(LdapProblem.Kind.CREATE_FAILED, e.getMessage());
    }

    /**
     * A failed request that carried {@code password}, as a throwable that cannot quote it: AD's
     * policy refusal as {@link LdapProblem.Kind#PASSWORD_REFUSED} with its reason, anything else as
     * {@code otherwise} with the directory's text, the password replaced. It keeps no cause.
     */
    private static PasswordRequestException passwordFailure(Throwable e, String password, LdapProblem.Kind otherwise) {
        String text = e.getMessage();
        LdapProblem problem = AdPassword.refusalReason(text, password)
                .map(reason -> LdapProblem.of(LdapProblem.Kind.PASSWORD_REFUSED, reason))
                .orElseGet(() -> LdapProblem.of(otherwise, AdPassword.scrub(text, password)));
        return new PasswordRequestException(problem, errorType(e));
    }

    /** A failure of a request that carried a password, already worded without it. */
    static final class PasswordRequestException extends RuntimeException {

        private final transient LdapProblem problem;
        private final ErrorType errorType;

        PasswordRequestException(LdapProblem problem, ErrorType errorType) {
            super(problem.english(), null, false, false);
            this.problem = problem;
            this.errorType = errorType;
        }

        LdapProblem problem() {
            return problem;
        }

        ErrorType errorType() {
            return errorType;
        }
    }

    /** Why {@link #readAttributes} of {@code dn} failed with {@code e}, structured. */
    public static LdapProblem readAttributesProblem(String dn, Throwable e) {
        return e instanceof org.springframework.ldap.NameNotFoundException
                ? LdapProblem.of(LdapProblem.Kind.ENTRY_NOT_FOUND, dn)
                : LdapProblem.of(LdapProblem.Kind.READ_FAILED, e.getMessage());
    }

    /**
     * Why {@link #update} with {@code attributes} failed with {@code e} (its result's throwable),
     * structured. Never contacts the directory: a refused add or remove carries the problem
     * {@link #update} already worked out. A caller should use the result only when its English
     * equals the failure's message.
     */
    public static LdapProblem updateProblem(Map<String, Object> attributes, Throwable e) {
        if (e instanceof RefusedUpdateException refused) {
            return refused.problem();
        }
        if (e instanceof PasswordRequestException carried) {
            return carried.problem();
        }
        return touchesSecret(attributes)
                ? LdapProblem.of(LdapProblem.Kind.UPDATE_REFUSED_REQUEST)
                : LdapProblem.of(LdapProblem.Kind.UPDATE_FAILED, e.getMessage());
    }

    /** Why {@link #delete} failed with {@code e}, structured. */
    public static LdapProblem deleteProblem(Throwable e) {
        return LdapProblem.of(LdapProblem.Kind.DELETE_FAILED, e.getMessage());
    }

    /** Why {@link #exists} failed with {@code e}, structured. */
    public static LdapProblem existsProblem(Throwable e) {
        return LdapProblem.of(LdapProblem.Kind.EXISTS_FAILED, e.getMessage());
    }

    /**
     * Removes attributes entirely.
     * <p>
     * {@link #update} can only REPLACE, which cannot express "this attribute had no value
     * before". Without removal, an undo that restores prior state would silently leave behind
     * every attribute the update introduced.
     *
     * @param dn             the distinguished name
     * @param attributeNames attributes to remove; an empty collection is a no-op success
     * @return operation result indicating success or failure
     */
    public OperationResult<Void> removeAttributes(String dn, java.util.Collection<String> attributeNames) {
        log.debug("Removing LDAP attributes {} from: {}", attributeNames, dn);

        if (attributeNames.isEmpty()) {
            return OperationResult.<Void>builder()
                    .success(true)
                    .message("No attributes to remove")
                    .build();
        }

        try {
            Name name = LdapNameBuilder.newInstance(dn).build();

            javax.naming.directory.ModificationItem[] mods =
                new javax.naming.directory.ModificationItem[attributeNames.size()];

            int i = 0;
            for (String attributeName : attributeNames) {
                mods[i++] = new javax.naming.directory.ModificationItem(
                    javax.naming.directory.DirContext.REMOVE_ATTRIBUTE,
                    new BasicAttribute(attributeName));
            }

            ldapTemplate.modifyAttributes(name, mods);

            log.info("LDAP attributes removed successfully from: {}", dn);

            return OperationResult.<Void>builder()
                    .success(true)
                    .message("Attributes removed successfully")
                    .build();

        } catch (Exception e) {
            log.error("Failed to remove LDAP attributes from '{}': {}", dn, e.getMessage());
            return OperationResult.<Void>builder()
                    .success(false)
                    .message("Failed to remove attributes: " + e.getMessage())
                    .errorType(errorType(e))
                    .throwable(e)
                    .build();
        }
    }

    /**
     * Deletes a user from LDAP.
     *
     * @param dn the distinguished name
     * @return operation result indicating success or failure
     */
    public OperationResult<Void> delete(String dn) {
        log.debug("Deleting LDAP user: {}", dn);

        try {
            Name name = LdapNameBuilder.newInstance(dn).build();

            ldapTemplate.unbind(name);

            log.info("LDAP user deleted successfully: {}", dn);

            return OperationResult.<Void>builder()
                    .success(true)
                    .message("User deleted successfully")
                    .build();

        } catch (Exception e) {
            log.error("Failed to delete LDAP user '{}': {}", dn, e.getMessage());
            return OperationResult.<Void>builder()
                    .success(false)
                    .message(deleteProblem(e).english())
                    .errorType(errorType(e))
                    .throwable(e)
                    .build();
        }
    }

    /**
     * Checks if an entry exists in LDAP.
     *
     * @param dn the distinguished name
     * @return operation result containing boolean indicating existence
     */
    public OperationResult<Boolean> exists(String dn) {
        log.debug("Checking if LDAP entry exists: {}", dn);

        try {
            Name name = LdapNameBuilder.newInstance(dn).build();

            Object result = ldapTemplate.lookup(name);
            boolean exists = result != null;

            log.debug("LDAP entry exists: {} = {}", dn, exists);

            return OperationResult.<Boolean>builder()
                    .success(true)
                    .data(exists)
                    .message(exists ? "Entry exists" : "Entry not found")
                    .build();

        } catch (org.springframework.ldap.NameNotFoundException e) {
            log.debug("LDAP entry does not exist: {}", dn);
            return OperationResult.<Boolean>builder()
                    .success(true)
                    .data(false)
                    .message("Entry not found")
                    .build();
        } catch (Exception e) {
            log.error("Error checking LDAP entry existence '{}': {}", dn, e.getMessage());
            return OperationResult.<Boolean>builder()
                    .success(false)
                    .message(existsProblem(e).english())
                    .errorType(errorType(e))
                    .throwable(e)
                    .build();
        }
    }

    /**
     * Verifies that an LDAP entry has expected attribute values.
     *
     * @param dn the distinguished name
     * @param expectedAttributes map of attribute names to expected values: a value, a list (the exact set, any
     *                           order) or a {contains, excludes} map; see LdapValueMatcher
     * @return operation result indicating if verification passed
     */
    public OperationResult<Boolean> verifyAttributes(String dn, Map<String, Object> expectedAttributes) {
        log.debug("Verifying LDAP attributes for: {}", dn);

        try {
            OperationResult<Map<String, Object>> readResult = readAttributes(dn);

            if (!readResult.isSuccess()) {
                return OperationResult.<Boolean>builder()
                        .success(false)
                        .data(false)
                        .message(readResult.getMessage())
                        .errorType(readResult.getErrorType().orElse(ErrorType.LDAP_ERROR))
                        .throwable(readResult.getThrowable().orElse(null))
                        .build();
            }

            Map<String, Object> actualAttributes = readResult.getData().orElseThrow();

            for (Map.Entry<String, Object> entry : expectedAttributes.entrySet()) {
                String mismatch = LdapValueMatcher.match(
                        entry.getKey(), entry.getValue(), actualAttributes.get(entry.getKey()));

                if (mismatch != null) {
                    log.warn(mismatch);

                    return OperationResult.<Boolean>builder()
                            .success(false)
                            .data(false)
                            .message(mismatch)
                            .errorType(ErrorType.VALIDATION_ERROR)
                            .build();
                }
            }

            log.debug("LDAP attribute verification successful for: {}", dn);

            return OperationResult.<Boolean>builder()
                    .success(true)
                    .data(true)
                    .message("Attribute verification successful")
                    .build();

        } catch (Exception e) {
            log.error("Error verifying LDAP attributes for '{}': {}", dn, e.getMessage());
            return OperationResult.<Boolean>builder()
                    .success(false)
                    .message("Verification error: " + e.getMessage())
                    .errorType(ErrorType.UNKNOWN_ERROR)
                    .throwable(e)
                    .build();
        }
    }

    /** How long a login check waits to connect and for an answer. */
    static final int LOGIN_TIMEOUT_MILLIS = 10_000;

    /**
     * Tries to log in as the entry at {@code dn} with {@code password} (ITF-33): a separate,
     * unpooled connection to the directory's URL, a simple bind as the entry's full DN, then closed.
     * The result is always a success carrying the {@link LoginOutcome}; for
     * {@link LoginOutcome#OTHER} its message is the directory's text with the password taken out.
     * Every refused attempt may count toward the directory's lockout policy: callers limit them.
     */
    public OperationResult<LoginOutcome> login(String dn, String password) {
        String fullDn = LoginCheck.fullDn(dn, settings.baseDn());
        java.util.Hashtable<String, Object> env = new java.util.Hashtable<>();
        env.put(javax.naming.Context.INITIAL_CONTEXT_FACTORY, "com.sun.jndi.ldap.LdapCtxFactory");
        env.put(javax.naming.Context.PROVIDER_URL, settings.url());
        env.put(javax.naming.Context.SECURITY_AUTHENTICATION, "simple");
        env.put(javax.naming.Context.SECURITY_PRINCIPAL, fullDn);
        env.put(javax.naming.Context.SECURITY_CREDENTIALS, password);
        env.put(javax.naming.Context.REFERRAL, "ignore");
        env.put("com.sun.jndi.ldap.connect.timeout", String.valueOf(LOGIN_TIMEOUT_MILLIS));
        env.put("com.sun.jndi.ldap.read.timeout", String.valueOf(LOGIN_TIMEOUT_MILLIS));
        env.put("com.sun.jndi.ldap.connect.pool", "false");
        DirContext context = null;
        try {
            context = new javax.naming.directory.InitialDirContext(env);
            log.info("Login check for {}: accepted", dn);
            return loginResult(LoginOutcome.ACCEPTED, "accepted");
        } catch (NamingException e) {
            LoginOutcome outcome = LoginCheck.classify(settings.type(), e);
            String detail = AdPassword.scrub(String.valueOf(e.getMessage()), password);
            log.info("Login check for {}: {} ({})", dn, outcome, detail);
            return loginResult(outcome, detail);
        } catch (RuntimeException e) {
            String detail = AdPassword.scrub(String.valueOf(e.getMessage()), password);
            log.info("Login check for {}: {} ({})", dn, LoginOutcome.OTHER, detail);
            return loginResult(LoginOutcome.OTHER, detail);
        } finally {
            if (context != null) {
                try {
                    context.close();
                } catch (NamingException ignored) {
                    // the check is over; a failed close changes nothing it found
                }
            }
        }
    }

    private static OperationResult<LoginOutcome> loginResult(LoginOutcome outcome, String detail) {
        return OperationResult.<LoginOutcome>builder().success(true).data(outcome).message(detail).build();
    }

    /**
     * Enables or disables the AD account at {@code dn} by changing only the "disabled" flag of its
     * {@code userAccountControl} (ITF-33): the value is read, then replaced. A missing value, more
     * than one, or one that is not a number fails, naming the attribute and the entry, and nothing
     * is written. Someone else's change between the read and the write is overwritten.
     */
    public OperationResult<Void> setEnabled(String dn, boolean enabled) {
        log.debug("Setting LDAP account {} enabled={}", dn, enabled);
        try {
            Name name = LdapNameBuilder.newInstance(dn).build();
            List<Object> values = ldapTemplate.lookup(name, new String[]{AccountControl.ATTRIBUTE},
                    (AttributesMapper<List<Object>>) attributes -> {
                        Attribute attribute = attributes.get(AccountControl.ATTRIBUTE);
                        List<Object> found = new ArrayList<>();
                        for (int i = 0; attribute != null && i < attribute.size(); i++) {
                            found.add(attribute.get(i));
                        }
                        return found;
                    });
            java.util.OptionalInt current = values.size() == 1 ? AccountControl.parse(values.get(0)) : java.util.OptionalInt.empty();
            if (current.isEmpty()) {
                LdapProblem problem = LdapProblem.of(LdapProblem.Kind.ACCOUNT_CONTROL_UNREADABLE, AccountControl.ATTRIBUTE, dn);
                log.error("Failed to set account state of '{}': {}", dn, problem.english());
                return OperationResult.<Void>builder()
                        .success(false)
                        .message(problem.english())
                        .errorType(ErrorType.LDAP_ERROR)
                        .throwable(new PasswordRequestException(problem, ErrorType.LDAP_ERROR))
                        .build();
            }
            int next = AccountControl.withEnabled(current.getAsInt(), enabled);
            ldapTemplate.modifyAttributes(name, new ModificationItem[]{new ModificationItem(DirContext.REPLACE_ATTRIBUTE,
                    new BasicAttribute(AccountControl.ATTRIBUTE, String.valueOf(next)))});
            log.info("LDAP account {} {}", dn, enabled ? "enabled" : "disabled");
            return OperationResult.<Void>builder().success(true).message(enabled ? "Account enabled" : "Account disabled").build();
        } catch (Exception e) {
            log.error("Failed to set account state of '{}': {}", dn, e.getMessage());
            return OperationResult.<Void>builder()
                    .success(false)
                    .message(accountStateProblem(dn, e).english())
                    .errorType(e instanceof org.springframework.ldap.NameNotFoundException ? ErrorType.NOT_FOUND : errorType(e))
                    .throwable(e)
                    .build();
        }
    }

    /** Why {@link #setEnabled} of {@code dn} failed with {@code e}, structured. */
    public static LdapProblem accountStateProblem(String dn, Throwable e) {
        if (e instanceof PasswordRequestException carried) {
            return carried.problem();
        }
        return e instanceof org.springframework.ldap.NameNotFoundException
                ? LdapProblem.of(LdapProblem.Kind.ENTRY_NOT_FOUND, dn)
                : LdapProblem.of(LdapProblem.Kind.UPDATE_FAILED, e.getMessage());
    }

    /**
     * The entries under the base, whole subtree, that have every one of {@code equalities}
     * (an AND of equality matches; values are escaped, so {@code *} and {@code (} are literal).
     * Asks for at most two: a step wants exactly one, and two are enough to say it is ambiguous.
     */
    public OperationResult<FindResult> find(Map<String, String> equalities) {
        log.debug("Finding LDAP entry by {}", equalities.keySet());
        try {
            org.springframework.ldap.filter.AndFilter filter = new org.springframework.ldap.filter.AndFilter();
            equalities.forEach((name, value) -> filter.and(new org.springframework.ldap.filter.EqualsFilter(name, value)));
            LdapQuery query = query().countLimit(2).attributes("1.1").filter(filter);
            List<String> dns = ldapTemplate.search(query,
                    (org.springframework.ldap.core.ContextMapper<String>) ctx ->
                            ((org.springframework.ldap.core.DirContextAdapter) ctx).getDn().toString());
            return OperationResult.<FindResult>builder()
                    .success(true)
                    .data(new FindResult(dns.size() > 2 ? dns.subList(0, 2) : dns))
                    .message("Found " + dns.size() + " entr" + (dns.size() == 1 ? "y" : "ies"))
                    .build();
        } catch (Exception e) {
            log.error("LDAP find failed: {}", e.getMessage());
            return OperationResult.<FindResult>builder()
                    .success(false)
                    .message(findProblem(e).english())
                    .errorType(errorType(e))
                    .throwable(e)
                    .build();
        }
    }

    /** Why {@link #find} failed with {@code e}, structured. */
    public static LdapProblem findProblem(Throwable e) {
        return LdapProblem.of(LdapProblem.Kind.FIND_FAILED, e.getMessage());
    }

    /**
     * Searches LDAP directory.
     *
     * @param baseDn base DN for search
     * @param filter LDAP search filter
     * @return operation result containing list of matching users
     */
    public OperationResult<List<LdapUser>> search(String baseDn, String filter) {
        log.debug("Searching LDAP: baseDn={}, filter={}", baseDn, filter);

        try {
            LdapQuery query = query()
                    .base(baseDn)
                    .filter(filter);

            List<LdapUser> results = ldapTemplate.search(query, new UserContextMapper());

            log.debug("LDAP search returned {} result(s)", results.size());

            return OperationResult.<List<LdapUser>>builder()
                    .success(true)
                    .data(results)
                    .message(String.format("Search returned %d result(s)", results.size()))
                    .build();

        } catch (Exception e) {
            log.error("LDAP search failed: {}", e.getMessage());
            return OperationResult.<List<LdapUser>>builder()
                    .success(false)
                    .message("Search failed: " + e.getMessage())
                    .errorType(errorType(e))
                    .throwable(e)
                    .build();
        }
    }

    /**
     * Context mapper to convert LDAP entry to LdapUser.
     */
    /**
     * The attribute names that have first-class getters on {@link LdapUser}. Everything else
     * read from the directory becomes a custom attribute.
     */
    private static final java.util.Set<String> MAPPED_ATTRIBUTES = java.util.Set.of(
            "cn", "sn", "givenName", "mail", "uid",
            "telephoneNumber", "title", "ou", "description");

    /**
     * Never surfaced. A password read back here would flow into an {@code as:} capture and
     * from there into the JSON result file — a credential written to disk by a test report.
     * The cost is that a password change cannot be undone by cleanup; that is the honest
     * trade, and it matches why ldap.delete registers no undo at all.
     */
    private static final String EXCLUDED_ATTRIBUTE = "userPassword";

    /** Never returned either: AD's password attribute (ITF-33). AD never sends it; other directories might. */
    private static boolean excluded(String id) {
        return EXCLUDED_ATTRIBUTE.equalsIgnoreCase(id) || AdPassword.ATTRIBUTE.equalsIgnoreCase(id);
    }

    /**
     * Maps every attribute the directory returns, not a fixed list.
     * <p>
     * The previous version read ten hardcoded names and never populated custom attributes,
     * which made {@link #verifyAttributes} report {@code actual=null} for any other attribute
     * even when the directory genuinely held a value — a false failure, not a missed one.
     */
    private static class UserContextMapper extends AbstractContextMapper<LdapUser> {
        @Override
        protected LdapUser doMapFromContext(DirContextOperations context) {
            LdapUser user = new LdapUser();
            user.setDn(context.getDn().toString());

            Attributes attributes = context.getAttributes();
            if (attributes == null) {
                return user;
            }

            try {
                NamingEnumeration<? extends Attribute> all = attributes.getAll();
                while (all.hasMore()) {
                    Attribute attribute = all.next();
                    String id = attribute.getID();

                    if (excluded(id)) {
                        continue;
                    }
                    if (MAPPED_ATTRIBUTES.contains(id)) {
                        // The first-class getters are typed String, so a multi-valued
                        // instance of one of these collapses to its first value — the same
                        // thing getStringAttribute did before.
                        setMapped(user, id, String.valueOf(attribute.get()));
                    } else {
                        user.addCustomAttribute(id, valueOf(attribute));
                    }
                }
            } catch (NamingException e) {
                // Returning a partially-populated entry would be a silent lie: callers would
                // read a missing attribute as absent rather than as unread. read() catches
                // this and reports it as an LDAP_ERROR.
                throw new org.springframework.ldap.UncategorizedLdapException(
                        "Failed to read attributes for " + context.getDn(), e);
            }

            return user;
        }

        private static void setMapped(LdapUser user, String id, String value) {
            switch (id) {
                case "cn" -> user.setCn(value);
                case "sn" -> user.setSn(value);
                case "givenName" -> user.setGivenName(value);
                case "mail" -> user.setMail(value);
                case "uid" -> user.setUid(value);
                case "telephoneNumber" -> user.setTelephoneNumber(value);
                case "title" -> user.setTitle(value);
                case "ou" -> user.setOu(value);
                case "description" -> user.setDescription(value);
                default -> throw new IllegalStateException("not a mapped attribute: " + id);
            }
        }
    }

    /**
     * Helper method to set attribute only if value is not null.
     */
    private void setAttributeIfNotNull(DirContextAdapter context, String name, Object value) {
        if (value != null) {
            context.setAttributeValue(name, value);
        }
    }

    /**
     * Extracts relative DN by removing base DN from full DN.
     * Spring LDAP automatically appends base DN, so we need to use relative DNs.
     *
     * @param fullDn the full distinguished name
     * @return relative DN without base DN
     */
    private String getRelativeDn(String fullDn) {
        // Spring LDAP will append the base DN, so if the DN already contains it,
        // we need to remove it to avoid duplication
        // For now, just return the DN as-is since we'll configure tests properly
        return fullDn;
    }
}
