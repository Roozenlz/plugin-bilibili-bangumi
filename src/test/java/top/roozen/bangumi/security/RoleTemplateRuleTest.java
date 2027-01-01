package top.roozen.bangumi.security;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import org.apache.commons.lang3.ArrayUtils;
import org.apache.commons.lang3.StringUtils;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.HttpMethod;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.yaml.snakeyaml.Yaml;
import run.halo.app.core.extension.Role;

/**
 * Directly parses src/main/resources/extensions/roleTemplate.yaml and evaluates all console API
 * endpoints using an exact port of Halo 2.23.0 RequestInfoFactory and RbacRequestEvaluation.
 *
 * <p>Note: run.halo.app:api:2.23.0 on the test classpath only exposes Role / Role.PolicyRule;
 * RequestInfoFactory and RbacRequestEvaluation live in Halo's application module, so the evaluator
 * below mirrors the Halo 2.23.0 source implementation verbatim.
 */
class RoleTemplateRuleTest {

    private static final String VIEW_ROLE = "role-template-bangumi-view";
    private static final String MANAGE_ROLE = "role-template-bangumi-cache-manage";
    private static final String API_BASE = "/apis/console.api.bangumi.roozen.top/v1alpha1";

    private static Map<String, ParsedRoleTemplate> templates;

    @BeforeAll
    static void loadRoleTemplates() throws IOException {
        Path yamlPath = Path.of("src/main/resources/extensions/roleTemplate.yaml");
        assertTrue(Files.exists(yamlPath), "roleTemplate.yaml must exist");
        templates = new LinkedHashMap<>();
        Yaml yaml = new Yaml();
        try (InputStream in = Files.newInputStream(yamlPath)) {
            for (Object doc : yaml.loadAll(in)) {
                if (!(doc instanceof Map<?, ?> map)) {
                    continue;
                }
                Map<?, ?> metadata = (Map<?, ?>) map.get("metadata");
                String name = String.valueOf(metadata.get("name"));
                Map<?, ?> annotations = (Map<?, ?>) metadata.get("annotations");
                List<String> dependencies = parseJsonStringArray(
                    annotations != null ? annotations.get(Role.ROLE_DEPENDENCIES_ANNO) : null
                );
                List<Role.PolicyRule> rules = new ArrayList<>();
                Object rawRules = map.get("rules");
                if (rawRules instanceof List<?> list) {
                    for (Object item : list) {
                        Map<?, ?> r = (Map<?, ?>) item;
                        rules.add(new Role.PolicyRule(
                            toStringArray(r.get("apiGroups")),
                            toStringArray(r.get("resources")),
                            toStringArray(r.get("resourceNames")),
                            toStringArray(r.get("nonResourceURLs")),
                            toStringArray(r.get("verbs"))
                        ));
                    }
                }
                templates.put(name, new ParsedRoleTemplate(name, dependencies, rules));
            }
        }
    }

    @Test
    void preservesExistingRoleNamesAndRemovesInvalidSubresourceRulesFromView() {
        assertTrue(templates.containsKey(VIEW_ROLE), "view role template name must stay unchanged");
        assertTrue(templates.containsKey(MANAGE_ROLE), "manage role template name must stay unchanged");

        ParsedRoleTemplate view = templates.get(VIEW_ROLE);
        List<String> viewResources = view.rules().stream()
            .flatMap(r -> Arrays.stream(r.getResources()))
            .toList();
        assertEquals(List.of("bangumis"), viewResources,
            "view role must only declare bangumis resource, not admin-stats or sync-status subresources");

        ParsedRoleTemplate manage = templates.get(MANAGE_ROLE);
        assertTrue(manage.dependencies().contains(VIEW_ROLE),
            "manage role must declare dependency on view role");
    }

    @Test
    void matchesHalo223RequestInfoParsingForSyncPaths() {
        Halo223RequestInfo subresourceReq = Halo223RequestInfoFactory.newRequestInfo(
            HttpMethod.POST, API_BASE + "/bangumis/-/sync");
        assertTrue(subresourceReq.isResourceRequest());
        assertEquals("console.api.bangumi.roozen.top", subresourceReq.apiGroup());
        assertEquals("bangumis", subresourceReq.resource());
        assertEquals("-", subresourceReq.name());
        assertEquals("sync", subresourceReq.subresource());
        assertEquals("create", subresourceReq.verb());

        // Halo 2.23.0 converts POST -> "create" before clearing isResourceRequest for /{resource}/{name}
        Halo223RequestInfo legacyReq = Halo223RequestInfoFactory.newRequestInfo(
            HttpMethod.POST, API_BASE + "/bangumis/sync");
        assertFalse(legacyReq.isResourceRequest());
        assertEquals(API_BASE + "/bangumis/sync", legacyReq.path());
        assertEquals("create", legacyReq.verb());
    }

    static Stream<Arguments> endpointPermissionMatrix() {
        return Stream.of(
            Arguments.of(HttpMethod.GET, API_BASE + "/bangumis", true, true, false),
            Arguments.of(HttpMethod.GET, API_BASE + "/bangumis/admin-stats", true, true, false),
            Arguments.of(HttpMethod.GET, API_BASE + "/bangumis/sync-status", true, true, false),
            Arguments.of(HttpMethod.PUT, API_BASE + "/bangumis/mark", false, true, false),
            Arguments.of(HttpMethod.POST, API_BASE + "/bangumis/-/sync", false, true, false),
            Arguments.of(HttpMethod.POST, API_BASE + "/bangumis/sync", false, true, false)
        );
    }

    @ParameterizedTest(name = "{0} {1} => view={2}, manage={3}, none={4}")
    @MethodSource("endpointPermissionMatrix")
    void enforcesPermissionMatrixAcrossAllSixEndpoints(
        HttpMethod method, String path, boolean viewAllowed, boolean manageAllowed, boolean noneAllowed
    ) {
        Halo223RequestInfo info = Halo223RequestInfoFactory.newRequestInfo(method, path);
        assertEquals(viewAllowed, Halo223RbacEvaluator.rulesAllow(info, effectiveRules(VIEW_ROLE)),
            "view role mismatch for " + method + " " + path);
        assertEquals(manageAllowed, Halo223RbacEvaluator.rulesAllow(info, effectiveRules(MANAGE_ROLE)),
            "manage role mismatch for " + method + " " + path);
        assertEquals(noneAllowed, Halo223RbacEvaluator.rulesAllow(info, List.of()),
            "unprivileged role mismatch for " + method + " " + path);
    }

    private static List<Role.PolicyRule> effectiveRules(String roleName) {
        List<Role.PolicyRule> collected = new ArrayList<>();
        collectRules(roleName, collected);
        return collected;
    }

    private static void collectRules(String roleName, List<Role.PolicyRule> out) {
        ParsedRoleTemplate tpl = templates.get(roleName);
        assertNotNull(tpl, "missing role template: " + roleName);
        out.addAll(tpl.rules());
        for (String dep : tpl.dependencies()) {
            collectRules(dep, out);
        }
    }

    private static String[] toStringArray(Object raw) {
        if (!(raw instanceof List<?> list)) {
            return new String[0];
        }
        return list.stream().map(String::valueOf).toArray(String[]::new);
    }

    private static List<String> parseJsonStringArray(Object raw) {
        if (raw == null) {
            return List.of();
        }
        String text = raw.toString().trim();
        if (!text.startsWith("[") || !text.endsWith("]")) {
            return List.of();
        }
        String inner = text.substring(1, text.length() - 1).trim();
        if (inner.isEmpty()) {
            return List.of();
        }
        return Arrays.stream(inner.split(","))
            .map(s -> s.trim().replaceAll("^\"|\"$", ""))
            .toList();
    }

    private record ParsedRoleTemplate(String name, List<String> dependencies, List<Role.PolicyRule> rules) {}

    private record Halo223RequestInfo(
        boolean isResourceRequest,
        String path,
        String verb,
        String apiPrefix,
        String apiGroup,
        String apiVersion,
        String resource,
        String name,
        String subresource,
        String subName
    ) {}

    /** Verbatim port of Halo 2.23.0 run.halo.app.security.authorization.RequestInfoFactory. */
    private static final class Halo223RequestInfoFactory {
        private static final Set<String> API_PREFIXES = Set.of("api", "apis");
        private static final Set<String> GROUPLESS_API_PREFIXES = Set.of("api");
        private static final Set<String> SPECIAL_VERBS = Set.of("proxy", "watch");
        private static final Set<String> NAMESPACE_SUBRESOURCES = Set.of("status", "finalize");

        static Halo223RequestInfo newRequestInfo(HttpMethod method, String rawPath) {
            MockServerHttpRequest request = MockServerHttpRequest.method(method, rawPath).build();
            String pathValue = request.getPath().pathWithinApplication().value();
            String verb = request.getMethod().name().toLowerCase();
            String apiPrefix = "";
            String apiGroup = "";
            String apiVersion = "";
            String resource = "";
            String name = "";
            String subresource = "";
            String subName = "";
            boolean isResourceRequest = false;

            String[] currentParts = splitPath(pathValue);
            if (currentParts.length < 3 || !API_PREFIXES.contains(currentParts[0])) {
                return new Halo223RequestInfo(false, pathValue, verb, apiPrefix, apiGroup, apiVersion,
                    resource, name, subresource, subName);
            }
            apiPrefix = currentParts[0];
            currentParts = Arrays.copyOfRange(currentParts, 1, currentParts.length);

            if (!GROUPLESS_API_PREFIXES.contains(apiPrefix)) {
                if (currentParts.length < 3) {
                    return new Halo223RequestInfo(false, pathValue, verb, apiPrefix, apiGroup, apiVersion,
                        resource, name, subresource, subName);
                }
                apiGroup = StringUtils.defaultString(currentParts[0]);
                currentParts = Arrays.copyOfRange(currentParts, 1, currentParts.length);
            }

            isResourceRequest = true;
            apiVersion = currentParts[0];
            currentParts = Arrays.copyOfRange(currentParts, 1, currentParts.length);

            if (SPECIAL_VERBS.contains(currentParts[0])) {
                if (currentParts.length < 2) {
                    throw new IllegalArgumentException("unable to determine kind and namespace from url, " + pathValue);
                }
                verb = currentParts[0];
                currentParts = Arrays.copyOfRange(currentParts, 1, currentParts.length);
            } else {
                verb = switch (request.getMethod().name().toUpperCase()) {
                    case "POST" -> "create";
                    case "GET", "HEAD" -> "get";
                    case "PUT" -> "update";
                    case "PATCH" -> "patch";
                    case "DELETE" -> "delete";
                    default -> "";
                };
            }

            if (Objects.equals(currentParts[0], "namespaces") && currentParts.length > 2
                && !NAMESPACE_SUBRESOURCES.contains(currentParts[2])) {
                currentParts = Arrays.copyOfRange(currentParts, 2, currentParts.length);
            } else if ("userspaces".equals(currentParts[0]) && currentParts.length > 2) {
                currentParts = Arrays.copyOfRange(currentParts, 2, currentParts.length);
            }

            String[] parts = currentParts;
            if (parts.length >= 3 && !SPECIAL_VERBS.contains(verb)) {
                subresource = parts[2];
                if (parts.length >= 4) {
                    subName = parts[3];
                }
            }
            if (parts.length >= 2) {
                name = parts[1];
            }
            if (parts.length >= 1) {
                resource = parts[0];
            }

            if (StringUtils.isNotBlank(name) && StringUtils.isBlank(subresource) && "create".equals(verb)) {
                isResourceRequest = false;
            }
            if (name.isEmpty() && "get".equals(verb)) {
                verb = Boolean.parseBoolean(request.getQueryParams().getFirst("watch")) ? "watch" : "list";
            }
            if (Objects.equals(verb, "delete") && Boolean.parseBoolean(request.getQueryParams().getFirst("all"))) {
                verb = "deletecollection";
            }

            return new Halo223RequestInfo(isResourceRequest, pathValue, verb, apiPrefix, apiGroup, apiVersion,
                resource, name, subresource, subName);
        }

        private static String[] splitPath(String path) {
            String stripped = StringUtils.strip(path, "/");
            return StringUtils.isEmpty(stripped) ? new String[0] : StringUtils.split(stripped, "/");
        }
    }

    /** Verbatim port of Halo 2.23.0 run.halo.app.security.authorization.RbacRequestEvaluation. */
    private static final class Halo223RbacEvaluator {
        static boolean rulesAllow(Halo223RequestInfo info, List<Role.PolicyRule> rules) {
            for (Role.PolicyRule rule : rules) {
                if (ruleAllows(info, rule)) {
                    return true;
                }
            }
            return false;
        }

        private static boolean ruleAllows(Halo223RequestInfo info, Role.PolicyRule rule) {
            if (info.isResourceRequest()) {
                String combinedResource = StringUtils.isNotBlank(info.subresource())
                    ? info.resource() + "/" + info.subresource()
                    : info.resource();
                return verbMatches(rule, info.verb())
                    && apiGroupMatches(rule, info.apiGroup())
                    && resourceMatches(rule, combinedResource, info.subresource())
                    && resourceNameMatches(rule, combineResourceName(info.name(), info.subName()));
            }
            return verbMatches(rule, info.verb()) && nonResourceURLMatches(rule, info.path());
        }

        private static String combineResourceName(String name, String subName) {
            if (StringUtils.isBlank(name)) return subName;
            if (StringUtils.isBlank(subName)) return name;
            return name + "/" + subName;
        }

        private static boolean verbMatches(Role.PolicyRule rule, String requestedVerb) {
            for (String v : rule.getVerbs()) {
                if ("*".equals(v) || Objects.equals(v, requestedVerb)) return true;
            }
            return false;
        }

        private static boolean apiGroupMatches(Role.PolicyRule rule, String requestedGroup) {
            for (String g : rule.getApiGroups()) {
                if ("*".equals(g) || Objects.equals(g, requestedGroup)) return true;
            }
            return false;
        }

        private static boolean resourceMatches(Role.PolicyRule rule, String combined, String subresource) {
            for (String r : rule.getResources()) {
                if ("*".equals(r) || Objects.equals(r, combined)) return true;
                if (StringUtils.isBlank(subresource)) continue;
                if (StringUtils.length(r) == StringUtils.length(subresource) + 2
                    && StringUtils.startsWith(r, "*/")
                    && StringUtils.startsWith(r, subresource)) {
                    return true;
                }
            }
            return false;
        }

        private static boolean resourceNameMatches(Role.PolicyRule rule, String requestedName) {
            if (ArrayUtils.isEmpty(rule.getResourceNames())) {
                return true;
            }
            String[] requestedParts = ArrayUtils.nullToEmpty(StringUtils.split(requestedName, "/"));
            for (String ruleName : rule.getResourceNames()) {
                String[] patternParts = StringUtils.split(ruleName, "/");
                for (int i = 0; i < patternParts.length; i++) {
                    String textPart = requestedParts.length > i ? requestedParts[i] : "";
                    if (!matchPart(patternParts[i], textPart)) {
                        return false;
                    }
                }
                return true;
            }
            return false;
        }

        private static boolean matchPart(String patternPart, String textPart) {
            if ("*".equals(patternPart)) return true;
            if (patternPart.startsWith("*")) return textPart.endsWith(patternPart.substring(1));
            if (patternPart.endsWith("*")) return textPart.startsWith(patternPart.substring(0, patternPart.length() - 1));
            return patternPart.equals(textPart);
        }

        private static boolean nonResourceURLMatches(Role.PolicyRule rule, String requestedURL) {
            for (String ruleURL : rule.getNonResourceURLs()) {
                if ("*".equals(ruleURL) || Objects.equals(ruleURL, requestedURL)) return true;
                if (StringUtils.endsWith(ruleURL, "*")
                    && StringUtils.startsWith(requestedURL, StringUtils.stripEnd(ruleURL, "*"))) {
                    return true;
                }
            }
            return false;
        }
    }
}
