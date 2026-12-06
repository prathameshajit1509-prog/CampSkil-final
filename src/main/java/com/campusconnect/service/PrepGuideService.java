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

    @Value("${campskil.ai.model:gemini-3.5-flash-lite}")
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
        String geminiError = null;
        if (!apiKey.isBlank()) {
            try {
                String systemPrompt = buildSystemPrompt(cleanMode, cleanTopic, studentOpt.orElse(null), driveOpt.orElse(null), allowProfile ? studentEmail : null);
                String reply = callGemini(apiKey, systemPrompt, message, history);
                if (reply != null && !reply.isBlank()) {
                    return Map.of(
                            "reply", reply.trim(),
                            "mode", cleanMode,
                            "provider", "gemini",
                            "suggestions", buildFollowUps(cleanMode, message, driveOpt.orElse(null))
                    );
                }
            } catch (Exception e) {
                geminiError = e.getMessage();
                System.err.println("[PREPGUIDE] Gemini fallback triggered: " + geminiError);
            }
        }

        String fallbackReply = buildDynamicBuiltinReply(cleanMode, cleanTopic, message, history, studentOpt.orElse(null), driveOpt.orElse(null));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("reply", fallbackReply);
        out.put("mode", cleanMode);
        out.put("provider", "builtin");
        out.put("suggestions", buildFollowUps(cleanMode, message, driveOpt.orElse(null)));
        if (geminiError != null) out.put("notice", "Gemini request failed (" + geminiError + "); served via built-in engine.");
        return out;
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
        body.put("systemInstruction", Map.of("parts", List.of(Map.of("text", systemPrompt))));
        body.put("contents", contents);
        body.put("generationConfig", Map.of("temperature", 0.6, "maxOutputTokens", 900));

        String targetModel = (modelName == null || modelName.isBlank()) ? "gemini-3.5-flash-lite" : modelName.replaceFirst("^models/", "").trim();
        HttpResponse<String> res = sendGeminiRequest(targetModel, apiKey, body);
        if (res.statusCode() == 404 && !"gemini-flash-latest".equals(targetModel)) {
            res = sendGeminiRequest("gemini-flash-latest", apiKey, body);
        }
        if (res.statusCode() < 200 || res.statusCode() >= 300) {
            throw new IllegalStateException("Gemini API HTTP " + res.statusCode());
        }

        JsonNode root = objectMapper.readTree(res.body());
        JsonNode textNode = root.path("candidates").path(0).path("content").path("parts").path(0).path("text");
        return textNode.isMissingNode() ? "" : textNode.asText("");
    }

    private HttpResponse<String> sendGeminiRequest(String model, String apiKey, Map<String, Object> body) throws Exception {
        String endpoint = "https://generativelanguage.googleapis.com/v1beta/models/" + model + ":generateContent";
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(endpoint))
                .timeout(Duration.ofSeconds(25))
                .header("Content-Type", "application/json")
                .header("x-goog-api-key", apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                .build();
        return httpClient.send(req, HttpResponse.BodyHandlers.ofString());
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

    private String buildDynamicBuiltinReply(
            String mode,
            String topic,
            String message,
            List<Map<String, String>> history,
            User student,
            OnCampusDrive drive) {

        String raw = message == null ? "" : message.trim();
        String lower = raw.toLowerCase();
        String targetCompany = drive != null ? drive.getCompanyName() : "Target Campus Drive";
        String targetRole = drive != null ? drive.getJobProfile() : "Software / Engineering Role";
        String reqSkills = drive != null && drive.getRequiredSkills() != null && !drive.getRequiredSkills().isBlank()
                ? drive.getRequiredSkills()
                : "DSA, OOPS, DBMS, SQL";
        String studentSkills = student != null && student.getTechnicalSkills() != null && !student.getTechnicalSkills().isBlank()
                ? student.getTechnicalSkills()
                : null;
        int assistantTurns = history == null ? 0 : (int) history.stream()
                .filter(h -> "assistant".equalsIgnoreCase(h.get("role")))
                .count();

        if ("review".equals(mode)) {
            return buildDynamicReviewReply(raw, lower, targetCompany, targetRole);
        }

        if ("mock".equals(mode)) {
            return buildDynamicMockReply(raw, lower, assistantTurns, history, targetCompany, targetRole, reqSkills);
        }

        // Concept Tutor Mode - inspect specific user terms dynamically
        String specificAnswer = matchSpecificConcept(lower, raw, targetCompany, targetRole);
        if (specificAnswer != null) {
            return specificAnswer;
        }

        // Personalized fallback referencing actual user words + drive/skill gap
        String focusTerm = extractFocusPhrase(raw);
        StringBuilder reply = new StringBuilder();
        reply.append("**PrepGuide Breakdown: ").append(focusTerm).append("** (").append(targetCompany).append(" — ").append(targetRole).append(")\n\n");
        if (studentSkills != null) {
            reply.append("- **Profile Fit:** ").append(computeSkillAlignment(reqSkills, studentSkills)).append("\n");
        }
        reply.append("- **What Interviewers Check Here:** How well you can apply `").append(focusTerm).append("` under real constraints (time/space complexity, failure modes, and trade-offs).\n");
        reply.append("- **How to Structure Your Answer:** Start with a 1-line definition, give 1 concrete implementation or complexity bound, and tie it to a project or problem you solved.\n\n");
        reply.append("_Note: Currently running in local **Built-in Prep Engine** mode. Add a free Gemini API key (`GEMINI_API_KEY`) for open-ended AI tutoring._");
        return reply.toString();
    }

    private String buildDynamicReviewReply(String raw, String lower, String company, String role) {
        String[] wordsArr = raw.split("\\s+");
        int words = raw.isBlank() ? 0 : wordsArr.length;
        boolean hasNumbers = lower.matches(".*\\d+.*") || lower.contains("%") || lower.contains("ms") || lower.contains("o(");
        boolean hasAction = containsAny(lower, "built", "designed", "implemented", "fixed", "optimized", "debugged", "created", "reduced", "tested", "led", "migrated");
        boolean hasTradeoff = containsAny(lower, "because", "trade-off", "tradeoff", "instead of", "compared to", "whereas", "however", "complexity");
        boolean usesFirstPerson = containsAny(lower, " i ", "my ", "i've", "i built", "i wrote") || lower.startsWith("i ");

        StringBuilder out = new StringBuilder();
        out.append("**Answer Review (").append(company).append(" — ").append(role).append(")**\n\n");
        out.append("- **Pacing (").append(words).append(" words):** ")
           .append(words < 25 ? "Too short for an interview answer — aim for 60 to 130 words (roughly 45–60 seconds spoken)."
                   : words > 180 ? "Too long — tighten background setup so the main technical decision stands out."
                   : "Well-sized for a clear spoken answer.")
           .append("\n");
        out.append("- **Ownership:** ").append(usesFirstPerson && hasAction
                ? "Good — you used clear first-person action verbs describing what you built or fixed."
                : "Clarify *your* specific contribution using concrete verbs (`I implemented...`, `I debugged...`).").append("\n");
        out.append("- **Technical Depth & Evidence:** ").append(hasNumbers
                ? "Includes concrete numbers or complexity bounds."
                : "No measurable result or complexity bound detected. Add latency, memory, dataset size, or Big-O improvement.").append("\n");
        out.append("- **Reasoning / Trade-offs:** ").append(hasTradeoff
                ? "Explains why you chose that approach over alternatives."
                : "Missing why you picked this design over alternatives — interviewers frequently ask *why not another approach?*").append("\n\n");

        if (words < 12) {
            out.append("Paste a complete 3–5 sentence draft answer (technical or behavioral) for a more specific line-by-line critique.");
        } else {
            out.append("**Suggested Polish:** Lead with the outcome in sentence 1, state your technical choice + reason (`because...`), and end with the verified metric.");
        }
        return out.toString();
    }

    private String buildDynamicMockReply(
            String raw,
            String lower,
            int assistantTurns,
            List<Map<String, String>> history,
            String company,
            String role,
            String reqSkills) {

        boolean wantsHr = containsAny(lower, "hr", "behavioral", "star", "team", "failure", "weakness", "why ");
        boolean wantsSysDesign = containsAny(lower, "system design", "scale", "cache", "rate limit", "load balancer", "architecture");
        boolean wantsDsa = containsAny(lower, "dsa", "algorithm", "coding", "array", "tree", "graph", "linked list", "dp", "harder");

        List<String> techQuestions = List.of(
                "Explain a scenario where choosing between an Array/HashMap vs a Tree/Heap completely changes query complexity. How do you decide?",
                "Given an unsorted array of N integers and target K, how do you find two numbers summing to K in O(N) time, and what breaks if memory is severely constrained?",
                "Walk me through how database indexing works under the hood and why adding indexes on every column hurts write-heavy tables.",
                "Describe a real bug or bottleneck you hit in one of your projects: how did you reproduce it, isolate the cause, and verify the fix?",
                "If two users click Submit simultaneously on a limited-slot drive or order, how do you prevent duplicate writes or race conditions in the backend?"
        );
        List<String> sysDesignQuestions = List.of(
                "How would you design a URL shortener handling 10,000 redirects/sec while keeping creation latency under 50ms?",
                "Design a rate limiter for login and OTP APIs so bots are blocked without locking out 500 students sharing one campus Wi-Fi IP.",
                "Suppose a placement portal slows down during peak result announcements. Walk through where you add caching, pagination, or async queues."
        );
        List<String> hrQuestions = List.of(
                "Tell me about a time a project requirement or deadline changed late. What trade-offs did you make?",
                "Describe a technical disagreement you had with a teammate and how you reached an objective decision.",
                "Tell me about a mistake or failed approach in a project and what engineering safeguard you changed afterward."
        );

        StringBuilder feedback = new StringBuilder();
        boolean isInitial = lower.contains("start") || assistantTurns == 0 || lower.length() < 20;
        if (!isInitial) {
            int wordCount = raw.split("\\s+").length;
            boolean mentionsComplexity = containsAny(lower, "o(", "log", "time", "space", "memory", "index", "cache", "lock", "hash", "queue", "acid", "thread", "star");
            feedback.append("**Interviewer Feedback on Your Answer:**\n");
            if (wordCount < 15) {
                feedback.append("- Your answer is quite brief (").append(wordCount).append(" words). In a live ").append(company).append(" interview, expand on *why* your approach works and cover at least one edge case.\n\n");
            } else if (mentionsComplexity) {
                feedback.append("- Good technical grounding — mentioning concrete mechanisms/complexity gives the interviewer clear signal.\n\n");
            } else {
                feedback.append("- Clear high-level reasoning. Strengthen it next by explicitly naming time/space complexity or potential failure cases.\n\n");
            }
        } else {
            feedback.append("**Mock Interview — ").append(company).append(" (").append(role).append(")**\n");
            feedback.append("_Focus Skills: ").append(cleanSummary(reqSkills)).append("_\n\n");
        }

        List<String> pool = wantsHr ? hrQuestions : (wantsSysDesign ? sysDesignQuestions : techQuestions);
        // Rotate by turn index + message hash so follow-up questions vary instead of repeating
        int idx = Math.floorMod(assistantTurns + (wantsDsa ? 1 : 0), pool.size());
        if (history != null && !history.isEmpty()) {
            String prevText = history.stream()
                    .filter(h -> "assistant".equalsIgnoreCase(h.get("role")))
                    .reduce((first, second) -> second)
                    .map(h -> h.get("text"))
                    .orElse("");
            if (prevText.contains(pool.get(idx))) {
                idx = (idx + 1) % pool.size();
            }
        }

        feedback.append("**Question ").append(assistantTurns + 1).append(":** ").append(pool.get(idx)).append("\n\n");
        feedback.append("Reply with your answer, or type `switch to HR` / `switch to System Design` / `switch to DSA`.");
        return feedback.toString();
    }

    private String matchSpecificConcept(String lower, String raw, String company, String role) {
        if (containsAny(lower, "two sum", "2 sum")) {
            return "**Two Sum (HashMap Pattern)**\n\n"
                    + "- **Naive:** Nested loop checking all pairs -> `O(N^2)` time, `O(1)` space.\n"
                    + "- **Optimal:** Single pass with HashMap storing `value -> index`. For each `num`, check if `target - num` is already in the map -> `O(N)` time, `O(N)` space.\n"
                    + "- **Edge Cases:** Don't reuse the same element twice (check map *before* inserting current element); if input is already sorted and you need values rather than indices, Two Pointers uses `O(1)` space.\n";
        }
        if (containsAny(lower, "linked list", "reverse", "cycle")) {
            return "**Linked List Patterns (Reverse & Cycle Detection)**\n\n"
                    + "- **Reverse Iteratively:** Maintain `prev = null`, `curr = head`. Each step: `next = curr.next`, `curr.next = prev`, `prev = curr`, `curr = next` -> `O(N)` time, `O(1)` space.\n"
                    + "- **Cycle Detection (Floyd's Tortoise & Hare):** Move `slow` by 1 and `fast` by 2. If they meet, a cycle exists. Reset one pointer to `head` and move both by 1 to find the exact cycle start.\n"
                    + "- **Pitfall:** Always check `fast != null && fast.next != null` before advancing.\n";
        }
        if (containsAny(lower, "binary search")) {
            return "**Binary Search & Search on Answer**\n\n"
                    + "- **Standard:** Sorted search in `O(log N)` using `mid = left + (right - left) / 2` to prevent integer overflow.\n"
                    + "- **Lower / Upper Bound:** Keep `ans = mid` and keep shrinking (`right = mid - 1` or `left = mid + 1`) to find first/last occurrence.\n"
                    + "- **Search on Answer:** Works on any monotonic predicate (e.g., Koko Eating Bananas, Allocate Books, Capacity to Ship Packages).\n";
        }
        if (containsAny(lower, "dynamic programming", " dp ", "memoization", "tabulation", "knapsack")) {
            return "**Dynamic Programming Framework**\n\n"
                    + "- **When DP Applies:** Overlapping subproblems + optimal substructure.\n"
                    + "- **Step-by-Step in Interviews:** 1) Define state `dp[i]` clearly in words, 2) Write base cases, 3) Write recurrence transition, 4) Optimize 2D table down to 1D row if it only depends on `i-1`.\n"
                    + "- **Must-Know Campus Patterns:** House Robber (1D), Coin Change / Knapsack (0/1 & Unbounded), LCS / Edit Distance (2D string DP).\n";
        }
        if (containsAny(lower, "oops", "oop", "polymorphism", "inheritance", "encapsulation", "abstraction", "interface", "abstract class")) {
            return "**OOP Principles for Campus Interviews**\n\n"
                    + "- **Encapsulation:** Bundle data + methods and restrict direct field mutation via access modifiers & getters/setters.\n"
                    + "- **Abstraction:** Expose *what* an object does via interfaces/abstract classes, hiding implementation.\n"
                    + "- **Polymorphism:** Compile-time (method overloading) vs Runtime (method overriding via dynamic dispatch).\n"
                    + "- **Interface vs Abstract Class (Java):** Abstract classes can hold instance state & constructors (`extends` single inheritance); interfaces define contracts (`implements` multiple).\n";
        }
        if (containsAny(lower, "spring", "rest", "jwt", "mvc", "jpa", "hibernate", "backend", "api")) {
            return "**Java / Spring Boot & REST API Interview Notes**\n\n"
                    + "- **IoC & DI:** Spring manages beans in ApplicationContext and injects dependencies via constructor injection (preferred for immutability and testing).\n"
                    + "- **REST Idempotency:** `GET`, `PUT`, `DELETE` are idempotent; `POST` is not. Return clear status codes (`200`, `201`, `400`, `401`, `403`, `404`, `409`).\n"
                    + "- **JPA N+1 Problem:** Loading lazy relationships inside a loop fires N extra SQL queries — fix with `JOIN FETCH`, `@EntityGraph`, or DTO projections.\n";
        }
        if (containsAny(lower, "react", "javascript", "dom", "async", "promise", "closure", "event loop", "frontend")) {
            return "**Frontend / JavaScript Interview Essentials**\n\n"
                    + "- **Event Loop:** Call stack executes synchronous code first, then **Microtask queue** (`Promise.then`, `await`), then **Macrotask queue** (`setTimeout`).\n"
                    + "- **Closures:** Inner functions retain lexical access to outer scope variables even after the outer function returns.\n"
                    + "- **React Rendering:** State updates trigger reconciliation via Virtual DOM; provide stable `key` props on lists (avoid array index when reordering) and avoid unnecessary re-renders.\n";
        }
        if (containsAny(lower, "sql", "dbms", "index", "acid", "join", "normalization", "bcnf")) {
            return "**DBMS & SQL Focus for " + company + "**\n\n"
                    + "- **Indexing:** B-Tree indexes speed up `WHERE`/`JOIN` reads to `O(log N)` at the cost of slower writes on `INSERT`/`UPDATE`.\n"
                    + "- **Transactions (ACID):** Atomicity, Consistency, Isolation (Read Uncommitted -> Serializable), Durability.\n"
                    + "- **Normalization vs Denormalization:** Normalize up to 3NF/BCNF to eliminate update anomalies; selectively denormalize for read-heavy reporting.\n"
                    + "- **Joins:** Know `INNER` vs `LEFT JOIN` and how `WHERE` vs `ON` conditions affect NULL unmatched rows.\n";
        }
        if (containsAny(lower, "os ", "operating system", "deadlock", "process", "thread", "mutex", "semaphore", "paging", "virtual memory")) {
            return "**Operating Systems Interview Essentials**\n\n"
                    + "- **Process vs Thread:** Processes have isolated virtual address spaces; threads within a process share heap memory (faster context switch, requires synchronization).\n"
                    + "- **Deadlock 4 Coffman Conditions:** Mutual Exclusion, Hold & Wait, No Preemption, Circular Wait — break any one (e.g., lock ordering) to prevent deadlock.\n"
                    + "- **Virtual Memory & Paging:** Maps virtual pages to physical frames via Page Table + TLB cache; page fault occurs when a referenced page isn't in RAM.\n";
        }
        if (containsAny(lower, "tcp", "udp", "http", "https", "dns", "network", "tls", "ssl")) {
            return "**Computer Networks Essentials**\n\n"
                    + "- **TCP vs UDP:** TCP uses 3-way handshake, ACKs, ordering, and congestion control (HTTP/SMTP); UDP is connectionless and low-overhead (video, DNS, gaming).\n"
                    + "- **HTTPS / TLS:** Asymmetric cryptography exchanges a session key (after verifying server certificate), then fast symmetric encryption (AES) protects all data.\n"
                    + "- **Typing a URL:** DNS lookup -> TCP handshake -> TLS handshake -> HTTP request/response -> Browser DOM/CSSOM render.\n";
        }
        if (containsAny(lower, "system", "scale", "cache", "redis", "rate limit", "load balancer", "tiny", "shortener", "cap theorem")) {
            return "**System Design Checklist (" + company + ")**\n\n"
                    + "- **Start with Scope:** Clarify users, QPS, read:write ratio, and latency budget before picking components.\n"
                    + "- **Core Scaling Stack:** Load Balancer -> Stateless App Servers -> Cache-Aside (Redis) -> Sharded/Indexed DB + Async Queue for heavy tasks (emails/PDFs).\n"
                    + "- **CAP Theorem:** Under network partition (P), choose **CP** (consistency/locks) vs **AP** (availability/eventual consistency).\n";
        }
        if (containsAny(lower, "dsa", "coding", "pattern", "time complexity", "big o", "data structure")) {
            return "**DSA Interview Playbook (" + role + ")**\n\n"
                    + "1. **State Constraints:** Check N (`N <= 10^5` -> `O(N)` or `O(N log N)`, `N <= 10^3` -> `O(N^2)`), negative numbers, duplicates.\n"
                    + "2. **Match Pattern:** Subarrays -> Sliding Window / Prefix Sum; Sorted -> Binary Search / Two Pointers; Dependencies -> Topological Sort; Next Greater -> Monotonic Stack.\n"
                    + "3. **Verify Edge Cases:** Empty input, single element, duplicates, integer overflow.\n";
        }
        if (containsAny(lower, "hr", "star", "introduce", "yourself", "strength", "weakness", "why ")) {
            return "**HR & Behavioral Answer Structure**\n\n"
                    + "- **Self-Intro (60 sec):** Present (degree/branch + key stack) -> Proof (1 flagship project + measurable outcome) -> Purpose (why `" + role + "` at `" + company + "`).\n"
                    + "- **STAR Behavioral Format:** Situation (15%), Task (10%), **Your** Action (55% — explain technical trade-offs), Result (20% — concrete impact).\n";
        }
        return null;
    }

    private String extractFocusPhrase(String raw) {
        if (raw == null || raw.isBlank()) return "Placement Prep";
        String cleaned = raw.replaceAll("\\s+", " ").trim();
        return cleaned.length() > 55 ? cleaned.substring(0, 52) + "..." : cleaned;
    }

    private boolean containsAny(String haystack, String... needles) {
        for (String n : needles) {
            if (haystack.contains(n)) return true;
        }
        return false;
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

        if ("Core CS".equalsIgnoreCase(category)) {
            out.add(practiceItem(
                    "Compare Process vs Thread and explain how a deadlock happens with the 4 Coffman conditions.",
                    difficulty,
                    "Give a lock-ordering example showing how breaking Circular Wait prevents deadlock.",
                    List.of("Shared heap vs isolated memory", "4 deadlock conditions", "Lock ordering or tryLock timeout")));
            out.add(practiceItem(
                    "Explain ACID isolation levels and how Dirty Read differs from Phantom Read in SQL.",
                    difficulty,
                    "Walk from Read Uncommitted to Serializable / MVCC.",
                    List.of("Dirty read vs Non-repeatable vs Phantom", "Row lock vs gap/range lock", "Performance trade-off of Serializable")));
            out.add(practiceItem(
                    "Trace everything from typing a URL in the browser until the first rendered byte on screen.",
                    difficulty,
                    "DNS -> TCP 3-way handshake -> TLS -> HTTP -> DOM parse.",
                    List.of("DNS cache hierarchy", "TCP SYN/SYN-ACK/ACK + TLS handshake", "Browser HTML/CSSOM render tree")));
            out.add(practiceItem(
                    "Why do B-Tree database indexes make reads faster yet slow down bulk inserts?",
                    difficulty,
                    "Balanced O(log N) search vs index page splits on writes.",
                    List.of("O(log N) lookup depth", "Page rebalancing on INSERT/UPDATE", "Composite index leftmost-prefix rule")));
            return out;
        }

        // Default Technical & DSA tailored to drive skills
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

    private List<String> buildFollowUps(String mode, String message, OnCampusDrive drive) {
        String co = drive != null ? drive.getCompanyName() : "my target drive";
        String lower = message == null ? "" : message.toLowerCase();
        if ("mock".equals(mode)) {
            return List.of(
                    "Ask me a harder DSA coding follow-up",
                    "Switch to a System Design question",
                    "Switch to an HR behavioral question"
            );
        }
        if ("review".equals(mode)) {
            return List.of(
                    "Rewrite this answer to be shorter and stronger",
                    "What follow-up questions would an interviewer ask next?",
                    "Switch to Mock Interview mode"
            );
        }
        if (lower.contains("sql") || lower.contains("dbms")) {
            return List.of("Explain SQL Query Optimization & EXPLAIN", "Compare Process vs Thread & Deadlocks", "Drill me for " + co);
        }
        if (lower.contains("dsa") || lower.contains("two sum") || lower.contains("linked list")) {
            return List.of("Explain Dynamic Programming framework", "Explain Binary Search on Answer", "Explain System Design Caching & Rate Limiters");
        }
        return List.of(
                "Explain OOP & Spring Boot interview concepts",
                "Explain SQL Indexing & ACID transactions",
                "Explain JavaScript Event Loop & React rendering"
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
