package com.campusconnect.service;

import com.campusconnect.model.DriveApplication;
import com.campusconnect.model.OnCampusDrive;
import com.campusconnect.model.User;
import com.campusconnect.repository.DriveApplicationRepository;
import com.campusconnect.repository.DriveRepository;
import com.campusconnect.repository.UserRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.*;

@Service
public class PrepGuideService {

    private final UserRepository users;
    private final DriveRepository drives;
    private final DriveApplicationRepository applications;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    @Value("${campskil.ai.api-key:}")
    private String configuredApiKey;

    @Value("${campskil.ai.model:gemini-2.5-flash}")
    private String modelName;

    public PrepGuideService(
            UserRepository users,
            DriveRepository drives,
            DriveApplicationRepository applications,
            ObjectMapper objectMapper) {
        this.users = users;
        this.drives = drives;
        this.applications = applications;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    private String resolveApiKey() {
        if (configuredApiKey != null && !configuredApiKey.isBlank()) {
            return configuredApiKey.trim();
        }
        String envKey = System.getenv("GEMINI_API_KEY");
        return envKey != null ? envKey.trim() : "";
    }

    public boolean isGeminiConfigured() {
        return !resolveApiKey().isBlank();
    }

    /** Builds context summary for the student and selected campus drive. */
    public Map<String, Object> buildStudentContext(String studentEmail, Long driveId, boolean allowProfile) {
        Map<String, Object> ctx = new LinkedHashMap<>();

        if (allowProfile && studentEmail != null && !studentEmail.isBlank()) {
            String cleanEmail = studentEmail.toLowerCase().trim();
            users.findByEmail(cleanEmail).ifPresent(u -> {
                ctx.put("name", safe(u.getFullName(), "Student"));
                ctx.put("branch", safe(u.getBranch(), ""));
                ctx.put("degree", safe(u.getDegree(), "B.Tech"));
                ctx.put("cgpa", u.getCgpa());
                ctx.put("skills", safe(u.getTechnicalSkills(), ""));
                ctx.put("projects", safe(u.getProjectsDescription(), ""));
            });

            List<Map<String, String>> appList = applications.findByStudentEmailIgnoreCase(cleanEmail).stream()
                    .map(a -> Map.of(
                            "company", safe(a.getCompanyName(), ""),
                            "role", safe(a.getJobProfile(), ""),
                            "status", safe(a.getStatus(), "Under Review")
                    ))
                    .toList();
            ctx.put("applications", appList);
        }

        List<Map<String, Object>> openDrives = drives.findAll().stream()
                .filter(d -> d.getDriveStatus() == null || "OPEN".equalsIgnoreCase(d.getDriveStatus()))
                .map(d -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", d.getId());
                    m.put("companyName", safe(d.getCompanyName(), ""));
                    m.put("jobProfile", safe(d.getJobProfile(), ""));
                    m.put("requiredSkills", safe(d.getRequiredSkills(), ""));
                    m.put("companyType", safe(d.getCompanyType(), ""));
                    m.put("minCgpa", d.getMinCgpa());
                    return m;
                })
                .toList();
        ctx.put("drives", openDrives);

        if (driveId != null) {
            drives.findById(driveId).ifPresent(d -> {
                Map<String, Object> selected = new LinkedHashMap<>();
                selected.put("id", d.getId());
                selected.put("companyName", safe(d.getCompanyName(), ""));
                selected.put("jobProfile", safe(d.getJobProfile(), ""));
                selected.put("requiredSkills", safe(d.getRequiredSkills(), ""));
                selected.put("companyType", safe(d.getCompanyType(), ""));
                selected.put("eligibilityCriteria", safe(d.getEligibilityCriteria(), ""));
                ctx.put("selectedDrive", selected);
            });
        }

        ctx.put("provider", isGeminiConfigured() ? "gemini" : "builtin");
        ctx.put("model", modelName);
        return ctx;
    }

    /** Handles interactive chat turns across Concept Tutor, Mock Interview, and Answer Review modes. */
    public Map<String, Object> chat(
            String studentEmail,
            Long driveId,
            String mode,
            String topic,
            String message,
            List<Map<String, String>> history,
            boolean allowProfile) {

        String cleanMode = normalizeMode(mode);
        String cleanTopic = safe(topic, "General Placement Prep");
        Optional<User> studentOpt = (allowProfile && studentEmail != null && !studentEmail.isBlank())
                ? users.findByEmail(studentEmail.toLowerCase().trim())
                : Optional.empty();
        Optional<OnCampusDrive> driveOpt = driveId != null ? drives.findById(driveId) : Optional.empty();

        String apiKey = resolveApiKey();
        if (!apiKey.isBlank()) {
            try {
                String systemPrompt = buildSystemPrompt(cleanMode, cleanTopic, studentOpt.orElse(null), driveOpt.orElse(null), allowProfile ? studentEmail : null);
                String reply = callGemini(apiKey, systemPrompt, message, history);
                if (reply != null && !reply.isBlank()) {
                    return Map.of(
                            "reply", reply.trim(),
                            "mode", cleanMode,
                            "provider", "gemini",
                            "suggestions", buildFollowUps(cleanMode, driveOpt.orElse(null))
                    );
                }
            } catch (Exception e) {
                System.err.println("[PREPGUIDE] Gemini fallback triggered: " + e.getMessage());
            }
        }

        String fallbackReply = buildBuiltinReply(cleanMode, cleanTopic, message, studentOpt.orElse(null), driveOpt.orElse(null));
        return Map.of(
                "reply", fallbackReply,
                "mode", cleanMode,
                "provider", "builtin",
                "suggestions", buildFollowUps(cleanMode, driveOpt.orElse(null))
        );
    }

    /** Generates a tailored 4-question practice set for the selected drive or topic. */
    public Map<String, Object> generatePracticeSet(
            String studentEmail,
            Long driveId,
            String category,
            String difficulty,
            boolean allowProfile) {

        String cleanCategory = safe(category, "Technical");
        String cleanDifficulty = safe(difficulty, "Intermediate");
        Optional<User> studentOpt = (allowProfile && studentEmail != null && !studentEmail.isBlank())
                ? users.findByEmail(studentEmail.toLowerCase().trim())
                : Optional.empty();
        Optional<OnCampusDrive> driveOpt = driveId != null ? drives.findById(driveId) : Optional.empty();

        String apiKey = resolveApiKey();
        if (!apiKey.isBlank()) {
            try {
                List<Map<String, Object>> geminiQs = generateViaGemini(apiKey, cleanCategory, cleanDifficulty, studentOpt.orElse(null), driveOpt.orElse(null));
                if (!geminiQs.isEmpty()) {
                    return Map.of("questions", geminiQs, "provider", "gemini");
                }
            } catch (Exception e) {
                System.err.println("[PREPGUIDE] Practice set fallback triggered: " + e.getMessage());
            }
        }

        return Map.of(
                "questions", buildBuiltinPracticeSet(cleanCategory, cleanDifficulty, studentOpt.orElse(null), driveOpt.orElse(null)),
                "provider", "builtin"
        );
    }

    private String normalizeMode(String mode) {
        if (mode == null) return "tutor";
        String m = mode.toLowerCase().trim();
        return List.of("tutor", "mock", "review").contains(m) ? m : "tutor";
    }

    private String buildSystemPrompt(String mode, String topic, User student, OnCampusDrive drive, String studentEmail) {
        StringBuilder sb = new StringBuilder();
        sb.append("You are CampSkil PrepGuide, a direct, practical campus placement interview coach for college engineering students.\n");
        sb.append("Formatting rules: Do not use emojis or filler praise. Be structured, concise, and actionable using plain headings or bullet points.\n");

        if ("mock".equals(mode)) {
            sb.append("Current Mode: MOCK INTERVIEW. Act as a real campus technical/HR interviewer. ");
            sb.append("Evaluate the student's previous answer briefly if they gave one (what was strong + what was missing), then ask exactly ONE focused next question.\n");
        } else if ("review".equals(mode)) {
            sb.append("Current Mode: ANSWER REVIEW. Critique the student's draft answer using clarity, technical accuracy, edge cases, and STAR structure, then provide a tighter improved version.\n");
        } else {
            sb.append("Current Mode: CONCEPT TUTOR. Explain clearly with complexity or architecture trade-offs and give a sample interview follow-up.\n");
        }

        sb.append("Selected Topic Focus: ").append(topic).append("\n");

        if (student != null) {
            sb.append("Student Profile: ")
              .append(safe(student.getDegree(), "B.Tech")).append(" ")
              .append(safe(student.getBranch(), "Engineering"))
              .append(student.getCgpa() != null ? ", CGPA " + student.getCgpa() : "")
              .append(", Skills: ").append(safe(student.getTechnicalSkills(), "Not specified"))
              .append("\n");
            if (student.getProjectsDescription() != null && !student.getProjectsDescription().isBlank()) {
                sb.append("Projects: ").append(student.getProjectsDescription()).append("\n");
            }
        }
        if (studentEmail != null && !studentEmail.isBlank()) {
            List<DriveApplication> apps = applications.findByStudentEmailIgnoreCase(studentEmail.trim());
            if (!apps.isEmpty()) {
                sb.append("Applied Drives: ");
                sb.append(apps.stream().map(a -> a.getCompanyName() + " (" + a.getJobProfile() + " - " + a.getStatus() + ")").toList());
                sb.append("\n");
            }
        }
        if (drive != null) {
            sb.append("Target Drive: ").append(drive.getCompanyName())
              .append(" - Role: ").append(drive.getJobProfile())
              .append(" (").append(safe(drive.getCompanyType(), "Company")).append(")")
              .append(", Required Skills: ").append(safe(drive.getRequiredSkills(), "Core CS & DSA"))
              .append("\n");
        }

        return sb.toString();
    }

    private String callGemini(String apiKey, String systemPrompt, String message, List<Map<String, String>> history) throws Exception {
        List<Map<String, Object>> contents = new ArrayList<>();

        if (history != null) {
            int start = Math.max(0, history.size() - 8);
            for (int i = start; i < history.size(); i++) {
                Map<String, String> turn = history.get(i);
                String text = turn.get("text");
                if (text == null || text.isBlank()) continue;
                String role = "assistant".equalsIgnoreCase(turn.get("role")) ? "model" : "user";
                contents.add(Map.of("role", role, "parts", List.of(Map.of("text", text))));
            }
        }
        contents.add(Map.of("role", "user", "parts", List.of(Map.of("text", message))));

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("system_instruction", Map.of("parts", List.of(Map.of("text", systemPrompt))));
        body.put("contents", contents);
        body.put("generationConfig", Map.of("temperature", 0.5, "maxOutputTokens", 900));

        String endpoint = "https://generativelanguage.googleapis.com/v1beta/models/" + modelName + ":generateContent?key=" + apiKey;
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(endpoint))
                .timeout(Duration.ofSeconds(25))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                .build();

        HttpResponse<String> res = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() < 200 || res.statusCode() >= 300) {
            throw new IllegalStateException("Gemini API HTTP " + res.statusCode());
        }

        JsonNode root = objectMapper.readTree(res.body());
        JsonNode textNode = root.path("candidates").path(0).path("content").path("parts").path(0).path("text");
        return textNode.isMissingNode() ? "" : textNode.asText("");
    }

    private List<Map<String, Object>> generateViaGemini(
            String apiKey,
            String category,
            String difficulty,
            User student,
            OnCampusDrive drive) throws Exception {

        StringBuilder prompt = new StringBuilder();
        prompt.append("Generate exactly 4 campus placement interview questions as a pure JSON array (no markdown fences) where each item has fields: ");
        prompt.append("\"question\", \"difficulty\", \"hint\", \"keyPoints\" (array of 3 concise bullet strings).\n");
        prompt.append("Category: ").append(category).append(", Difficulty: ").append(difficulty).append(".\n");
        if (drive != null) {
            prompt.append("Company: ").append(drive.getCompanyName())
                  .append(", Role: ").append(drive.getJobProfile())
                  .append(", Required Skills: ").append(safe(drive.getRequiredSkills(), "DSA, Core CS")).append(".\n");
        }
        if (student != null && student.getTechnicalSkills() != null && !student.getTechnicalSkills().isBlank()) {
            prompt.append("Candidate Skills: ").append(student.getTechnicalSkills()).append(".\n");
        }

        String raw = callGemini(apiKey, "Output valid JSON only. No emojis. No markdown formatting.", prompt.toString(), List.of());
        String cleaned = raw.trim();
        if (cleaned.startsWith("```")) {
            cleaned = cleaned.replaceAll("^```[a-zA-Z]*\\s*", "").replaceAll("\\s*```$", "").trim();
        }
        JsonNode arr = objectMapper.readTree(cleaned);
        if (!arr.isArray()) return List.of();

        List<Map<String, Object>> list = new ArrayList<>();
        for (JsonNode n : arr) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("question", n.path("question").asText(""));
            item.put("difficulty", n.path("difficulty").asText(difficulty));
            item.put("hint", n.path("hint").asText(""));
            List<String> pts = new ArrayList<>();
            n.path("keyPoints").forEach(p -> pts.add(p.asText()));
            item.put("keyPoints", pts);
            if (!item.get("question").toString().isBlank()) {
                list.add(item);
            }
        }
        return list;
    }

    private String buildBuiltinReply(String mode, String topic, String message, User student, OnCampusDrive drive) {
        String lower = message == null ? "" : message.toLowerCase();
        String targetCompany = drive != null ? drive.getCompanyName() : "Target Campus Drive";
        String targetRole = drive != null ? drive.getJobProfile() : "Software / Engineering Role";
        String reqSkills = drive != null && drive.getRequiredSkills() != null && !drive.getRequiredSkills().isBlank()
                ? drive.getRequiredSkills()
                : "DSA, OOPS, DBMS, SQL";
        String studentSkills = student != null && student.getTechnicalSkills() != null && !student.getTechnicalSkills().isBlank()
                ? student.getTechnicalSkills()
                : null;

        if ("review".equals(mode)) {
            int words = message == null ? 0 : message.trim().split("\\s+").length;
            boolean hasMetrics = lower.matches(".*\\d+.*") || lower.contains("%") || lower.contains("ms") || lower.contains("o(");
            StringBuilder out = new StringBuilder();
            out.append("**Answer Review (").append(targetCompany).append(" — ").append(targetRole).append(")**\n\n");
            out.append("- Length check: ").append(words).append(" words. ")
               .append(words < 35 ? "Too brief — expand with concrete technical steps or impact." : words > 180 ? "Slightly long — aim for 60 to 120 seconds spoken clarity." : "Good length for a live interview turn.")
               .append("\n");
            out.append("- Evidence & Metrics: ")
               .append(hasMetrics ? "Includes concrete numbers or complexity analysis." : "Missing measurable impact or time/space complexity. Add one concrete metric (latency, O(N), users, or accuracy).")
               .append("\n");
            out.append("- Structure: Lead with the direct conclusion first, then explain approach/trade-offs, and finish with the outcome.\n\n");
            out.append("**Next Step:** Paste a refined 4-sentence version or switch to Mock Interview to test follow-up questioning.");
            return out.toString();
        }

        if ("mock".equals(mode)) {
            if (lower.contains("start") || lower.length() < 25) {
                return "**Mock Interview — " + targetCompany + " (" + targetRole + ")**\n\n"
                        + "**Question 1:** Given your focus on " + cleanSummary(reqSkills) + ", walk me through one project or problem where you had to optimize performance or handle an unexpected edge case. Explain what you changed and why.\n\n"
                        + "Answer in 4-6 clear sentences. When you reply, I will critique it and ask the technical follow-up.";
            }
            return "**Interviewer Feedback:**\n"
                    + "- You stated your approach clearly. In a real " + targetCompany + " round, the interviewer will next probe edge cases and failure behavior.\n\n"
                    + "**Follow-Up Question:**\n"
                    + "If input size or concurrency grows 10x in that scenario, which bottleneck breaks first, and what data structure, index, or caching strategy fixes it?\n\n"
                    + "(Reply to continue, or ask for a System Design / DSA / HR round.)";
        }

        // Concept Tutor mode - match common topics accurately
        StringBuilder reply = new StringBuilder();
        if (lower.contains("sql") || lower.contains("dbms") || lower.contains("index") || lower.contains("acid") || lower.contains("join")) {
            reply.append("**Core DBMS / SQL Focus for ").append(targetCompany).append("**\n\n")
                 .append("- **Indexing:** B-Tree indexes turn O(N) full table scans into O(log N) lookups, at the cost of extra write overhead on INSERT/UPDATE.\n")
                 .append("- **Transactions (ACID):** Know Atomicity (rollback on partial failure), Isolation levels (Read Committed vs Serializable), and how dirty/phantom reads happen.\n")
                 .append("- **Query Writing:** Practice `GROUP BY` + `HAVING`, window functions (`ROW_NUMBER`, `DENSE_RANK`), and avoiding `SELECT *` in production joins.\n");
        } else if (lower.contains("dsa") || lower.contains("array") || lower.contains("tree") || lower.contains("graph") || lower.contains("dp") || lower.contains("time complexity")) {
            reply.append("**DSA Interview Approach (").append(targetRole).append(")**\n\n")
                 .append("1. **Clarify constraints first:** Input bounds (N <= 10^5 implies O(N) or O(N log N)), duplicates, sorted vs unsorted, negative values.\n")
                 .append("2. **Brute force -> Bottleneck -> Optimal:** State the naive complexity aloud in 20 seconds before optimizing with HashMap, Two Pointers, Sliding Window, or Monotonic Stack.\n")
                 .append("3. **Dry run edge cases:** Empty input, single element, already sorted, cycle/disconnected graph.\n");
        } else if (lower.contains("system") || lower.contains("scale") || lower.contains("cache") || lower.contains("api") || lower.contains("load")) {
            reply.append("**System Design Checklist (").append(targetCompany).append(")**\n\n")
                 .append("- **Requirements & Scale:** Clarify QPS, read/write ratio, and latency budget before drawing components.\n")
                 .append("- **Core Path:** Client -> API Gateway / Load Balancer -> Stateless Service -> Cache (Redis) -> Primary DB + Async Queue for slow jobs.\n")
                 .append("- **Trade-offs to mention:** Cache invalidation strategy, rate limiting, SQL vs NoSQL partitioning key, and database indexing.\n");
        } else if (lower.contains("hr") || lower.contains("star") || lower.contains("intro") || lower.contains("yourself") || lower.contains("strength") || lower.contains("weakness")) {
            reply.append("**HR & Behavioral Structure (STAR Method)**\n\n")
                 .append("- **Situation & Task (20%):** Give 1-2 sentences of context so the interviewer understands stakes.\n")
                 .append("- **Action (55%):** Focus strictly on *your* decisions, code, debugging, or coordination — say \"I\", not \"we\".\n")
                 .append("- **Result (25%):** End with concrete outcome (time saved, bug prevented, metric improved, or lesson applied).\n");
        } else {
            reply.append("**Preparation Plan: ").append(targetCompany).append(" (").append(targetRole).append(")**\n\n")
                 .append("- **Required Skills:** ").append(reqSkills).append("\n");
            if (studentSkills != null) {
                reply.append("- **Your Listed Skills:** ").append(studentSkills).append("\n")
                     .append("- **Gap Check:** ").append(computeSkillAlignment(reqSkills, studentSkills)).append("\n");
            }
            reply.append("- **Topic Focus (").append(topic).append("):** Prioritize 2 coding patterns (Sliding Window / Trees), SQL joins & indexing, and 1 clean walkthrough of your main project architecture.\n");
        }

        reply.append("\n**Recommended Next Prompt:** Ask me for a specific question from `").append(cleanSummary(reqSkills)).append("`, or switch to Mock Interview mode.");
        return reply.toString();
    }

    private List<Map<String, Object>> buildBuiltinPracticeSet(
            String category,
            String difficulty,
            User student,
            OnCampusDrive drive) {

        String company = drive != null ? drive.getCompanyName() : "Campus Placement";
        String role = drive != null ? drive.getJobProfile() : "Software Engineer";
        String skills = drive != null && drive.getRequiredSkills() != null && !drive.getRequiredSkills().isBlank()
                ? drive.getRequiredSkills()
                : (student != null && student.getTechnicalSkills() != null && !student.getTechnicalSkills().isBlank()
                    ? student.getTechnicalSkills()
                    : "DSA, Java/Python, SQL");

        List<Map<String, Object>> out = new ArrayList<>();
        if ("HR & Behavioral".equalsIgnoreCase(category)) {
            out.add(practiceItem(
                    "Walk through a time a project requirement changed late for " + role + ". How did you re-prioritize?",
                    difficulty,
                    "Use STAR: focus on impact trade-offs and communication with teammates.",
                    List.of("State the constraint clearly", "Explain what scope was kept vs deferred", "Highlight on-time delivery")));
            out.add(practiceItem(
                    "Why are you targeting " + company + " (" + role + ") over other offers?",
                    difficulty,
                    "Connect your skills (" + cleanSummary(skills) + ") to the team's engineering work.",
                    List.of("Reference specific tech/domain match", "Avoid generic flattery", "Mention growth you seek in Year 1")));
            out.add(practiceItem(
                    "Describe a disagreement over code or design inside a team project and how you resolved it.",
                    difficulty,
                    "Show objectivity: benchmarks, prototypes, or team consensus.",
                    List.of("Focus on the technical trade-off", "Listen and validate the other view", "Describe objective decision criteria")));
            out.add(practiceItem(
                    "Tell me about a tough debugging issue you solved on your own.",
                    difficulty,
                    "Walk step-by-step from symptom -> reproduction -> root cause -> prevention.",
                    List.of("Mention logs/tests used", "Identify true root cause", "Note what safeguard you added")));
            return out;
        }

        if ("System Design".equalsIgnoreCase(category)) {
            out.add(practiceItem(
                    "Design the backend API and database schema for a campus placement drive application tracker supporting " + company + "-scale bursts.",
                    difficulty,
                    "Prevent duplicate applications under concurrent clicks.",
                    List.of("Unique constraint on (drive_id, student_email)", "Paginated applicant queries", "Status indexing & audit timestamps")));
            out.add(practiceItem(
                    "How would you add a Redis cache in front of SQL for read-heavy drive listings without showing stale deadlines?",
                    difficulty,
                    "Discuss Cache-Aside + TTL + explicit invalidation on write.",
                    List.of("Cache-aside read pattern", "Invalidate key on drive edit/close", "Graceful fallback if Redis is down")));
            out.add(practiceItem(
                    "How would you rate-limit OTP / login endpoints to stop abuse without blocking genuine campus Wi-Fi users?",
                    difficulty,
                    "Combine per-email token bucket with IP bursts rather than pure IP blocking.",
                    List.of("Sliding window / Token bucket per email", "Campus NAT shared-IP consideration", "HTTP 429 + Retry-After header")));
            out.add(practiceItem(
                    "Compare synchronous email/PDF generation during HTTP request vs asynchronous queue processing.",
                    difficulty,
                    "Discuss latency spikes, retries, and dead-letter handling.",
                    List.of("Fast 202 Accepted response", "Worker retries with backoff", "Idempotency keys to avoid duplicate emails")));
            return out;
        }

        // Default Technical / DSA / Core CS tailored to drive skills
        out.add(practiceItem(
                "[" + company + "] Given an array of student CGPA/skill scores, find the top K candidates eligible for " + role + " in better than O(N log N).",
                difficulty,
                "Maintain a Min-Heap of size K -> O(N log K) time, O(K) space.",
                List.of("Clarify ties & K bounds", "Use min-heap of size K", "Compare heap vs Quickselect trade-offs")));
        out.add(practiceItem(
                "Explain how you would debug a slow query on a 5M-row applications table filtered by company_id and status.",
                difficulty,
                "Mention EXPLAIN plan, composite index column order, and avoiding leading-wildcard LIKE.",
                List.of("Run EXPLAIN / query analyzer", "Composite index (company_id, status)", "Watch write amplification")));
        out.add(practiceItem(
                "Deep-dive on your strongest skill in [" + cleanSummary(skills) + "]: explain one subtle pitfall engineers hit in production.",
                difficulty,
                "Pick a real mechanism (e.g., N+1 queries, race condition, memory leak, hash collision).",
                List.of("Give a concrete symptom", "Explain internal runtime cause", "Show exact fix or pattern")));
        out.add(practiceItem(
                "Explain thread safety vs immutability when multiple concurrent requests update the same resource state.",
                difficulty,
                "Compare synchronized locks, optimistic versioning (@Version), and atomic DB updates.",
                List.of("Lost update anomaly example", "Optimistic vs pessimistic locking", "Atomic conditional SQL update")));
        return out;
    }

    private Map<String, Object> practiceItem(String question, String difficulty, String hint, List<String> keyPoints) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("question", question);
        m.put("difficulty", difficulty);
        m.put("hint", hint);
        m.put("keyPoints", keyPoints);
        return m;
    }

    private List<String> buildFollowUps(String mode, OnCampusDrive drive) {
        String co = drive != null ? drive.getCompanyName() : "my target drive";
        if ("mock".equals(mode)) {
            return List.of(
                    "Ask me a harder DSA follow-up",
                    "Switch to a System Design question",
                    "Ask me an HR behavioral question"
            );
        }
        if ("review".equals(mode)) {
            return List.of(
                    "Rewrite this answer to be shorter and stronger",
                    "What follow-up questions would an interviewer ask next?",
                    "Switch to Mock Interview mode"
            );
        }
        return List.of(
                "Drill me on skills needed for " + co,
                "Give me 3 likely interview questions for my profile",
                "Explain the hardest Core CS question recruiters ask"
        );
    }

    private String computeSkillAlignment(String reqRaw, String studentRaw) {
        Set<String> have = new HashSet<>();
        for (String s : studentRaw.toLowerCase().split("[,|]")) {
            if (!s.trim().isBlank()) have.add(s.trim());
        }
        List<String> matched = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        for (String req : reqRaw.split("[,|]")) {
            String clean = req.trim();
            if (clean.isBlank()) continue;
            boolean ok = have.stream().anyMatch(h -> h.contains(clean.toLowerCase()) || clean.toLowerCase().contains(h));
            if (ok) matched.add(clean);
            else missing.add(clean);
        }
        if (missing.isEmpty() && !matched.isEmpty()) {
            return "Strong match across " + String.join(", ", matched) + ".";
        }
        return "Matched: " + (matched.isEmpty() ? "None yet" : String.join(", ", matched))
                + " | Revise/Add: " + (missing.isEmpty() ? "None" : String.join(", ", missing));
    }

    private String cleanSummary(String raw) {
        return raw.length() > 70 ? raw.substring(0, 67) + "..." : raw;
    }

    private String safe(String val, String fallback) {
        return (val == null || val.isBlank()) ? fallback : val.trim();
    }
}
