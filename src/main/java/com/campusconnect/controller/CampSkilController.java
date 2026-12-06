package com.campusconnect.controller;

import com.campusconnect.model.*;
import com.campusconnect.repository.*;
import com.campusconnect.service.OtpService;
import com.campusconnect.service.PdfGeneratorService;
import com.campusconnect.service.PrepGuideService;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.*;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@RestController
@RequestMapping("/api")
@CrossOrigin(origins = "*")
public class CampSkilController {
    private static final String OWNER_SUPER_ADMIN_EMAIL = "prathameshajit1509@gmail.com";
    private final Set<String> activeOwnerTokens = ConcurrentHashMap.newKeySet();

    private final DriveRepository drives;
    private final JobRoleRepository roles;
    private final PdfGeneratorService pdf;
    private final UserRepository users;
    private final RoleRepository roleRepo;
    private final OtpService otpService;
    private final DriveApplicationRepository applications;
    private final TpoNoticeRepository notices;
    private final StudentDocumentRepository documents;
    private final PrepGuideService prepGuide;
    private final PasswordEncoder passwordEncoder;

    public CampSkilController(DriveRepository d, JobRoleRepository r, PdfGeneratorService p,
                              UserRepository u, RoleRepository roleRepo, OtpService otpService,
                              DriveApplicationRepository applications, TpoNoticeRepository notices,
                              StudentDocumentRepository documents, PrepGuideService prepGuide,
                              PasswordEncoder passwordEncoder) {
        this.drives = d;
        this.roles = r;
        this.pdf = p;
        this.users = u;
        this.roleRepo = roleRepo;
        this.otpService = otpService;
        this.applications = applications;
        this.notices = notices;
        this.documents = documents;
        this.prepGuide = prepGuide;
        this.passwordEncoder = passwordEncoder;
    }

    @GetMapping("/health")
    public Map<String, String> health() {
        return Map.of("status", "ok", "application", "CampSkil API");
    }

    // ---------- OTP Endpoints ----------

    @PostMapping("/auth/otp/send")
    public ResponseEntity<?> sendOtp(@RequestBody Map<String, String> payload) {
        String email = payload.get("email");
        if (email == null || email.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Email is required"));
        }
        try {
            otpService.sendOtp(email.toLowerCase().trim());
            return ResponseEntity.ok(Map.of("message", "OTP sent to " + email));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of("error", "Failed to send OTP. Please try again."));
        }
    }

    @PostMapping("/auth/otp/verify")
    public ResponseEntity<?> verifyOtp(@RequestBody Map<String, String> payload) {
        String email = payload.get("email");
        String code  = payload.get("code");
        if (email == null || code == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "Email and code are required"));
        }
        boolean valid = otpService.verifyOtp(email.toLowerCase().trim(), code.trim());
        if (!valid) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(Map.of("error", "Invalid or expired OTP"));
        }
        users.findByEmail(email.toLowerCase().trim()).ifPresent(u -> {
            u.setEmailVerified(true);
            users.save(u);
        });
        String cleanEmail = email.toLowerCase().trim();
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("message", "Email verified successfully");
        if (OWNER_SUPER_ADMIN_EMAIL.equalsIgnoreCase(cleanEmail)) {
            String ownerToken = UUID.randomUUID().toString();
            activeOwnerTokens.add(ownerToken);
            resp.put("ownerToken", ownerToken);
        }
        return ResponseEntity.ok(resp);
    }

    @GetMapping("/auth/owner-session")
    public Map<String, Object> checkOwnerSession(
            @RequestHeader(value = "X-Actor-Email", required = false) String actorEmail,
            @RequestHeader(value = "X-Owner-Token", required = false) String ownerToken) {
        return Map.of("authorized", isOwnerViewer(actorEmail, ownerToken));
    }

    @PostMapping("/auth/logout")
    public ResponseEntity<?> logoutOwnerSession(
            @RequestHeader(value = "X-Owner-Token", required = false) String ownerToken) {
        if (ownerToken != null && !ownerToken.isBlank()) {
            activeOwnerTokens.remove(ownerToken.trim());
        }
        return ResponseEntity.ok(Map.of("message", "Logged out"));
    }

    @PostMapping("/auth/init-owner-password")
    public ResponseEntity<?> initOwnerPassword(@RequestBody Map<String, String> payload) {
        String email = asNullableString(payload.get("email"));
        String password = asNullableString(payload.get("password"));
        if (email == null || password == null || !OWNER_SUPER_ADMIN_EMAIL.equalsIgnoreCase(email)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Not authorized"));
        }
        Optional<User> opt = users.findByEmail(OWNER_SUPER_ADMIN_EMAIL);
        if (opt.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        User owner = opt.get();
        if ("DEV_OWNER_MANAGED".equals(owner.getPassword())) {
            owner.setPassword(passwordEncoder.encode(password));
            users.save(owner);
            return ResponseEntity.ok(Map.of("message", "Owner developer password initialized"));
        }
        if (!verifyAndUpgradePassword(owner, password)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "Incorrect Developer Password!"));
        }
        return ResponseEntity.ok(Map.of("message", "Owner verified"));
    }

    private boolean isBcryptHash(String stored) {
        return stored != null && (stored.startsWith("$2a$") || stored.startsWith("$2b$") || stored.startsWith("$2y$"));
    }

    private boolean verifyAndUpgradePassword(User u, String rawPassword) {
        if (u == null || rawPassword == null || rawPassword.isBlank()) return false;
        String stored = u.getPassword();
        if (stored == null || stored.isBlank()
                || "OAUTH_GOOGLE_USER".equals(stored)
                || "DEV_OWNER_MANAGED".equals(stored)) {
            return false;
        }
        if (isBcryptHash(stored)) {
            return passwordEncoder.matches(rawPassword, stored);
        }
        if (rawPassword.equals(stored)) {
            u.setPassword(passwordEncoder.encode(rawPassword));
            users.save(u);
            return true;
        }
        return false;
    }

    private String asNullableString(Object val) {
        if (val == null) return null;
        String s = val.toString().trim();
        return s.isEmpty() ? null : s;
    }

    private boolean isProtectedOwner(User u) {
        return u != null && OWNER_SUPER_ADMIN_EMAIL.equalsIgnoreCase(u.getEmail());
    }

    private boolean isOwnerEmail(String email) {
        return email != null && OWNER_SUPER_ADMIN_EMAIL.equalsIgnoreCase(email.trim());
    }

    private boolean isOwnerViewer(String actorEmail, String ownerToken) {
        return isOwnerEmail(actorEmail)
            && ownerToken != null
            && !ownerToken.isBlank()
            && activeOwnerTokens.contains(ownerToken.trim());
    }

    private boolean hasPrivilegedAdminRole(User u) {
        return u != null && u.getRoles().stream()
            .anyMatch(r -> "ROLE_ADMIN".equals(r.getName()) || "ROLE_SUPER_ADMIN".equals(r.getName()));
    }

    private boolean isSuperAdminActor(String actorEmail, String ownerToken) {
        if (actorEmail == null || actorEmail.isBlank()) return false;
        String clean = actorEmail.toLowerCase().trim();
        if (OWNER_SUPER_ADMIN_EMAIL.equalsIgnoreCase(clean)) {
            return isOwnerViewer(clean, ownerToken);
        }
        return users.findByEmail(clean)
            .filter(u -> "APPROVED".equalsIgnoreCase(u.getAccountStatus()))
            .map(u -> u.getRoles().stream().anyMatch(r -> "ROLE_SUPER_ADMIN".equals(r.getName())))
            .orElse(false);
    }

    private boolean isAdminOrOwnerActor(String actorEmail, String ownerToken) {
        if (isOwnerViewer(actorEmail, ownerToken)) return true;
        if (actorEmail == null || actorEmail.isBlank() || isOwnerEmail(actorEmail)) return false;
        return users.findByEmail(actorEmail.toLowerCase().trim())
            .filter(u -> "APPROVED".equalsIgnoreCase(u.getAccountStatus()))
            .map(this::hasPrivilegedAdminRole)
            .orElse(false);
    }

    private boolean isTpoOrOwnerActor(String actorEmail, String ownerToken) {
        if (isOwnerViewer(actorEmail, ownerToken)) return true;
        if (actorEmail == null || actorEmail.isBlank() || isOwnerEmail(actorEmail)) return false;
        return users.findByEmail(actorEmail.toLowerCase().trim())
            .filter(u -> "APPROVED".equalsIgnoreCase(u.getAccountStatus()))
            .map(u -> u.getRoles().stream().anyMatch(r -> "ROLE_TPO".equals(r.getName())))
            .orElse(false);
    }

    // ---------- Users & TPO Auth Endpoints ----------
    @GetMapping("/users")
    public List<Map<String, Object>> getUsers(
            @RequestHeader(value = "X-Actor-Email", required = false) String actorEmail,
            @RequestHeader(value = "X-Owner-Token", required = false) String ownerToken) {
        boolean ownerViewer = isOwnerViewer(actorEmail, ownerToken);
        return users.findAll().stream()
            .filter(u -> ownerViewer || !isProtectedOwner(u))
            .map(u -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", u.getId());
                m.put("email", u.getEmail());
                m.put("fullName", u.getFullName() != null ? u.getFullName() : "");
                m.put("phoneNumber", u.getPhoneNumber() != null ? u.getPhoneNumber() : "");
                m.put("degree", u.getDegree() != null ? u.getDegree() : "");
                m.put("branch", u.getBranch() != null ? u.getBranch() : "");
                m.put("cgpa", u.getCgpa());
                m.put("collegeUid", u.getCollegeUid() != null ? u.getCollegeUid() : "");
                m.put("accountStatus", u.getAccountStatus());
                m.put("emailVerified", u.isEmailVerified());
                m.put("oauthDummy", "OAUTH_GOOGLE_USER".equals(u.getPassword()));
                m.put("ownerAccount", isProtectedOwner(u));
                m.put("roles", u.getRoles().stream().map(Role::getName).toList());
                return m;
            }).toList();
    }

    @PostMapping("/users/register")
    public ResponseEntity<?> registerUser(@RequestBody Map<String, Object> payload) {
        String email = asNullableString(payload.get("email"));
        if (email == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "Email is required"));
        }
        email = email.toLowerCase();
        if (users.findByEmail(email).isPresent()) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", "Email already registered"));
        }

        String phone = asNullableString(payload.containsKey("phone") ? payload.get("phone") : payload.get("phoneNumber"));
        if (phone == null || !phone.matches("^[0-9+\\-\\s]{7,15}$")) {
            return ResponseEntity.badRequest().body(Map.of("error", "Valid phone number is required"));
        }

        String rawPass = asNullableString(payload.get("password"));
        if (rawPass == null || rawPass.length() < 6) {
            return ResponseEntity.badRequest().body(Map.of("error", "Password must be at least 6 characters"));
        }

        User u = new User();
        u.setEmail(email);
        u.setPassword(passwordEncoder.encode(rawPass));
        u.setFullName(asNullableString(payload.containsKey("name") ? payload.get("name") : payload.get("fullName")));
        u.setPhoneNumber(phone);
        u.setBranch(asNullableString(payload.containsKey("dept") ? payload.get("dept") : payload.get("branch")));
        u.setDegree(Optional.ofNullable(asNullableString(payload.get("degree"))).orElse("B.Tech"));
        u.setCollegeUid(asNullableString(payload.containsKey("enrollment") ? payload.get("enrollment") : payload.get("collegeUid")));
        u.setAccountStatus("APPROVED");
        u.setEmailVerified(false);

        Object cgpaObj = payload.get("cgpa");
        if (cgpaObj != null && !cgpaObj.toString().isBlank()) {
            try {
                u.setCgpa(Double.parseDouble(cgpaObj.toString()));
            } catch (Exception ignored) {}
        }

        Role studentRole = roleRepo.findByName("ROLE_STUDENT").orElseGet(() -> roleRepo.save(new Role("ROLE_STUDENT")));
        u.setRoles(Set.of(studentRole));

        User saved = users.save(u);
        return ResponseEntity.status(201).body(Map.of(
            "message", "User registered successfully. Please verify your email.",
            "id", saved.getId(),
            "email", saved.getEmail(),
            "name", saved.getFullName() != null ? saved.getFullName() : ""
        ));
    }

    @PostMapping("/tpo/register")
    public ResponseEntity<?> registerTpo(@RequestBody Map<String, String> payload) {
        String email = payload.get("email");
        String uid = payload.get("uid");
        if (email == null || email.isBlank() || uid == null || uid.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Email and College TPO UID are required"));
        }
        email = email.toLowerCase().trim();
        String trimmedUid = uid.trim();

        if (users.findByEmail(email).isPresent()) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", "Email is already registered"));
        }
        boolean uidExists = users.findAll().stream()
            .anyMatch(u -> u.getCollegeUid() != null && u.getCollegeUid().equalsIgnoreCase(trimmedUid));
        if (uidExists) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", "This College UID is already registered"));
        }

        String rawPass = asNullableString(payload.get("password"));
        if (rawPass == null || rawPass.length() < 6) {
            return ResponseEntity.badRequest().body(Map.of("error", "Password must be at least 6 characters"));
        }

        User u = new User();
        u.setEmail(email);
        u.setPassword(passwordEncoder.encode(rawPass));
        u.setFullName(payload.getOrDefault("name", "TPO Officer"));
        u.setCollegeUid(trimmedUid);
        u.setDegree("Placement Cell");
        u.setBranch("Administration");
        u.setAccountStatus("PENDING");
        u.setEmailVerified(false);

        Role tpoRole = roleRepo.findByName("ROLE_TPO").orElseGet(() -> roleRepo.save(new Role("ROLE_TPO")));
        u.setRoles(Set.of(tpoRole));

        User saved = users.save(u);
        return ResponseEntity.status(201).body(Map.of(
            "message", "TPO access request submitted. Pending Super Admin approval.",
            "id", saved.getId(),
            "email", saved.getEmail(),
            "status", saved.getAccountStatus()
        ));
    }

    @PostMapping("/users/login")
    public ResponseEntity<?> loginUser(@RequestBody Map<String, String> payload) {
        String email = payload.get("email");
        String password = payload.get("password");
        if (email == null || password == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "Email and password are required"));
        }
        Optional<User> opt = users.findByEmail(email.toLowerCase().trim());
        if (opt.isEmpty() || !verifyAndUpgradePassword(opt.get(), password)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "Invalid email or password"));
        }
        User u = opt.get();
        if ("PENDING".equalsIgnoreCase(u.getAccountStatus())) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Your account is still pending approval."));
        }
        if ("REJECTED".equalsIgnoreCase(u.getAccountStatus())) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Your account request was declined."));
        }

        List<String> roleNames = u.getRoles().stream().map(Role::getName).toList();
        if (roleNames.contains("ROLE_STUDENT") && (u.getPhoneNumber() == null || u.getPhoneNumber().isBlank())) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(Map.of("error", "Phone number is required on your profile before logging in."));
        }
        String primaryRole = (isProtectedOwner(u) || roleNames.contains("ROLE_SUPER_ADMIN")) ? "Super Admin"
            : roleNames.contains("ROLE_ADMIN") ? "Admin"
            : roleNames.contains("ROLE_TPO") ? "TPO"
            : "Student";

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", u.getId());
        body.put("email", u.getEmail());
        body.put("name", u.getFullName() != null ? u.getFullName() : "");
        body.put("dept", u.getBranch() != null ? u.getBranch() : "");
        body.put("cgpa", u.getCgpa() != null ? u.getCgpa() : "");
        body.put("uid", u.getCollegeUid() != null ? u.getCollegeUid() : "");
        body.put("role", primaryRole);
        body.put("roles", roleNames);
        body.put("accountStatus", u.getAccountStatus());
        body.put("emailVerified", u.isEmailVerified());
        return ResponseEntity.ok(body);
    }

    @PutMapping("/users/profile")
    public ResponseEntity<?> updateProfile(
            @RequestHeader(value = "X-Actor-Email", required = false) String actorEmail,
            @RequestHeader(value = "X-Owner-Token", required = false) String ownerToken,
            @RequestBody Map<String, Object> payload) {
        String email = asNullableString(payload.get("email"));
        if (email == null) return ResponseEntity.badRequest().body(Map.of("error", "Email is required"));
        if (isOwnerEmail(email) && !isOwnerViewer(actorEmail, ownerToken)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Not authorized"));
        }
        Optional<User> opt = users.findByEmail(email.toLowerCase());
        if (opt.isEmpty()) return ResponseEntity.notFound().build();
        User u = opt.get();
        if (payload.containsKey("phone")) {
            String phone = asNullableString(payload.get("phone"));
            if (phone == null || !phone.matches("^[0-9+\\-\\s]{7,15}$")) {
                return ResponseEntity.badRequest().body(Map.of("error", "Valid phone number is required"));
            }
            u.setPhoneNumber(phone);
        }
        if (payload.containsKey("dept")) u.setBranch(asNullableString(payload.get("dept")));
        if (payload.containsKey("enrollment")) u.setCollegeUid(asNullableString(payload.get("enrollment")));
        if (payload.containsKey("cgpa")) {
            try { u.setCgpa(Double.parseDouble(payload.get("cgpa").toString())); } catch (Exception ignored) {}
        }
        if (payload.containsKey("skills")) u.setTechnicalSkills(asNullableString(payload.get("skills")));
        if (payload.containsKey("projects")) u.setProjectsDescription(asNullableString(payload.get("projects")));
        users.save(u);
        return ResponseEntity.ok(Map.of("message", "Profile updated successfully"));
    }

    @Transactional
    @PostMapping("/users/delete")
    public ResponseEntity<?> deleteAccount(@RequestBody Map<String, String> payload) {
        String email = payload.get("email");
        String password = payload.get("password");
        String code = payload.get("otp");

        if (email == null || password == null || code == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "Email, password, and OTP are required"));
        }

        email = email.toLowerCase().trim();
        if (OWNER_SUPER_ADMIN_EMAIL.equalsIgnoreCase(email)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(Map.of("error", "Primary Super Admin account cannot be removed."));
        }

        Optional<User> opt = users.findByEmail(email);
        if (opt.isPresent()) {
            User u = opt.get();
            if (!"OAUTH_GOOGLE_USER".equals(u.getPassword()) && !verifyAndUpgradePassword(u, password)) {
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "Incorrect password"));
            }
        }

        boolean valid = otpService.verifyOtp(email, code.trim());
        if (!valid) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("error", "Invalid or expired OTP code"));
        }

        applications.deleteAllByStudentEmailIgnoreCase(email);
        documents.deleteAllByStudentEmailIgnoreCase(email);
        if (opt.isPresent()) {
            users.delete(opt.get());
            System.out.println("[ACCOUNT] User account deleted from database: " + email);
        } else {
            System.out.println("[ACCOUNT] Account verified via OTP and purged: " + email);
        }

        return ResponseEntity.ok(Map.of("message", "Account successfully deleted"));
    }

    // ---------- Student Credentials & Documents Endpoints ----------
    @PostMapping("/credentials/upload")
    public ResponseEntity<?> uploadDocument(
            @RequestHeader(value = "X-Actor-Email", required = false) String actorEmail,
            @RequestHeader(value = "X-Owner-Token", required = false) String ownerToken,
            @RequestParam("file") MultipartFile file,
            @RequestParam("studentEmail") String studentEmail,
            @RequestParam("docType") String docType,
            @RequestParam(value = "skillName", required = false) String skillName) {
        if (file == null || file.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Please select a PDF file to upload"));
        }
        String originalName = file.getOriginalFilename() != null ? file.getOriginalFilename() : "document.pdf";
        if (!originalName.toLowerCase().endsWith(".pdf")) {
            return ResponseEntity.badRequest().body(Map.of("error", "Only PDF files are allowed"));
        }
        String cleanEmail = studentEmail.toLowerCase().trim();
        if (isOwnerEmail(cleanEmail) && !isOwnerViewer(actorEmail, ownerToken)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Not authorized"));
        }
        String cleanType = docType.toUpperCase().trim();
        if (!List.of("AADHAAR", "RESULT", "SKILL_CERT").contains(cleanType)) {
            return ResponseEntity.badRequest().body(Map.of("error", "Invalid document type"));
        }

        try {
            StudentDocument doc;
            if ("AADHAAR".equals(cleanType) || "RESULT".equals(cleanType)) {
                doc = documents.findFirstByStudentEmailIgnoreCaseAndDocType(cleanEmail, cleanType)
                    .orElseGet(StudentDocument::new);
            } else {
                doc = new StudentDocument();
            }

            doc.setStudentEmail(cleanEmail);
            doc.setDocType(cleanType);
            doc.setSkillName(asNullableString(skillName));
            doc.setFileName(originalName);
            doc.setContentType(file.getContentType() != null ? file.getContentType() : "application/pdf");
            doc.setFileSize(file.getSize());
            doc.setData(file.getBytes());
            doc.setUploadedAt(LocalDateTime.now());

            StudentDocument saved = documents.save(doc);
            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("id", saved.getId());
            meta.put("docType", saved.getDocType());
            meta.put("skillName", saved.getSkillName() != null ? saved.getSkillName() : "");
            meta.put("fileName", saved.getFileName());
            meta.put("fileSize", saved.getFileSize());
            meta.put("uploadedAt", saved.getUploadedAt());
            return ResponseEntity.status(201).body(meta);
        } catch (IOException e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of("error", "Failed to read uploaded file"));
        }
    }

    @GetMapping("/credentials/docs")
    public List<Map<String, Object>> listDocuments(
            @RequestHeader(value = "X-Actor-Email", required = false) String actorEmail,
            @RequestHeader(value = "X-Owner-Token", required = false) String ownerToken,
            @RequestParam("studentEmail") String studentEmail) {
        String cleanEmail = studentEmail.trim();
        if (isOwnerEmail(cleanEmail) && !isOwnerViewer(actorEmail, ownerToken)) {
            return List.of();
        }
        return documents.findByStudentEmailIgnoreCase(cleanEmail).stream().map(d -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", d.getId());
            m.put("docType", d.getDocType());
            m.put("skillName", d.getSkillName() != null ? d.getSkillName() : "");
            m.put("fileName", d.getFileName());
            m.put("fileSize", d.getFileSize());
            m.put("uploadedAt", d.getUploadedAt());
            return m;
        }).toList();
    }

    @GetMapping("/credentials/docs/{id}/download")
    public ResponseEntity<byte[]> downloadDocument(
            @RequestHeader(value = "X-Actor-Email", required = false) String actorEmail,
            @RequestHeader(value = "X-Owner-Token", required = false) String ownerToken,
            @PathVariable Long id) {
        Optional<StudentDocument> opt = documents.findById(id);
        if (opt.isEmpty()) return ResponseEntity.notFound().build();
        StudentDocument d = opt.get();
        if (isOwnerEmail(d.getStudentEmail()) && !isOwnerViewer(actorEmail, ownerToken)) {
            return ResponseEntity.notFound().build();
        }
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_PDF);
        headers.setContentDisposition(ContentDisposition.inline().filename(d.getFileName()).build());
        return new ResponseEntity<>(d.getData(), headers, HttpStatus.OK);
    }

    @DeleteMapping("/credentials/docs/{id}")
    public ResponseEntity<?> deleteDocument(
            @RequestHeader(value = "X-Actor-Email", required = false) String actorEmail,
            @RequestHeader(value = "X-Owner-Token", required = false) String ownerToken,
            @PathVariable Long id) {
        Optional<StudentDocument> opt = documents.findById(id);
        if (opt.isEmpty()) return ResponseEntity.notFound().build();
        if (isOwnerEmail(opt.get().getStudentEmail()) && !isOwnerViewer(actorEmail, ownerToken)) {
            return ResponseEntity.notFound().build();
        }
        documents.deleteById(id);
        return ResponseEntity.ok(Map.of("message", "Document removed"));
    }

    // ---------- TPO Dashboard Stats & Students Endpoints ----------
    @GetMapping("/tpo/stats")
    public Map<String, Object> getTpoStats(
            @RequestHeader(value = "X-Actor-Email", required = false) String actorEmail,
            @RequestHeader(value = "X-Owner-Token", required = false) String ownerToken) {
        boolean ownerViewer = isOwnerViewer(actorEmail, ownerToken);
        List<OnCampusDrive> allDrives = drives.findAll();
        long activeDrives = allDrives.stream()
            .filter(d -> d.getDriveStatus() == null || "OPEN".equalsIgnoreCase(d.getDriveStatus()))
            .count();

        long totalStudents = users.findAll().stream()
            .filter(u -> ownerViewer || !isProtectedOwner(u))
            .filter(u -> u.getRoles().stream().anyMatch(r -> "ROLE_STUDENT".equals(r.getName())))
            .count();

        List<DriveApplication> allApps = applications.findAll().stream()
            .filter(a -> ownerViewer || !isOwnerEmail(a.getStudentEmail()))
            .toList();
        long shortlistedCount = allApps.stream()
            .filter(a -> a.getStatus() != null && (a.getStatus().toLowerCase().contains("shortlist") || "Selected".equalsIgnoreCase(a.getStatus())))
            .count();
        long selectedCount = allApps.stream()
            .filter(a -> "Selected".equalsIgnoreCase(a.getStatus()))
            .count();

        return Map.of(
            "activeDrives", activeDrives,
            "totalDrives", allDrives.size(),
            "totalStudents", totalStudents,
            "totalApplications", allApps.size(),
            "shortlistedCount", shortlistedCount,
            "selectedCount", selectedCount,
            "totalNotices", notices.count()
        );
    }

    @GetMapping("/tpo/students")
    public List<Map<String, Object>> getTpoStudents(
            @RequestHeader(value = "X-Actor-Email", required = false) String actorEmail,
            @RequestHeader(value = "X-Owner-Token", required = false) String ownerToken,
            @RequestParam(required = false) String branch,
            @RequestParam(required = false) Double minCgpa) {
        boolean ownerViewer = isOwnerViewer(actorEmail, ownerToken);
        return users.findAll().stream()
            .filter(u -> ownerViewer || !isProtectedOwner(u))
            .filter(u -> u.getRoles().stream().anyMatch(r -> "ROLE_STUDENT".equals(r.getName())))
            .filter(u -> branch == null || branch.isBlank() || "all".equalsIgnoreCase(branch)
                || (u.getBranch() != null && u.getBranch().equalsIgnoreCase(branch.trim())))
            .filter(u -> minCgpa == null || (u.getCgpa() != null && u.getCgpa() >= minCgpa))
            .map(u -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", u.getId());
                m.put("name", u.getFullName() != null ? u.getFullName() : "Student");
                m.put("email", u.getEmail());
                m.put("phone", u.getPhoneNumber() != null ? u.getPhoneNumber() : "");
                m.put("branch", u.getBranch() != null ? u.getBranch() : "");
                m.put("cgpa", u.getCgpa() != null ? u.getCgpa() : 0.0);
                m.put("degree", u.getDegree() != null ? u.getDegree() : "B.Tech");
                m.put("skills", u.getTechnicalSkills() != null ? u.getTechnicalSkills() : "");
                m.put("enrollment", u.getCollegeUid() != null ? u.getCollegeUid() : "");
                m.put("emailVerified", u.isEmailVerified());
                return m;
            })
            .toList();
    }

    // ---------- Drives Endpoints ----------
    @GetMapping("/drives")
    public List<OnCampusDrive> getDrives() {
        return drives.findAll();
    }

    @PostMapping("/drives")
    public ResponseEntity<?> createDrive(
            @RequestHeader(value = "X-Actor-Email", required = false) String actorEmail,
            @RequestHeader(value = "X-Owner-Token", required = false) String ownerToken,
            @RequestBody OnCampusDrive d) {
        if (!isTpoOrOwnerActor(actorEmail, ownerToken)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Only approved TPOs can post campus drives."));
        }
        if (d.getDriveStatus() == null || d.getDriveStatus().isBlank()) {
            d.setDriveStatus("OPEN");
        }
        return ResponseEntity.status(201).body(drives.save(d));
    }

    @PutMapping("/drives/{id}")
    public ResponseEntity<?> updateDrive(
            @RequestHeader(value = "X-Actor-Email", required = false) String actorEmail,
            @RequestHeader(value = "X-Owner-Token", required = false) String ownerToken,
            @PathVariable Long id,
            @RequestBody OnCampusDrive updated) {
        if (!isTpoOrOwnerActor(actorEmail, ownerToken)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Only approved TPOs can modify campus drives."));
        }
        Optional<OnCampusDrive> opt = drives.findById(id);
        if (opt.isEmpty()) return ResponseEntity.notFound().build();

        OnCampusDrive d = opt.get();
        if (updated.getCompanyName() != null) d.setCompanyName(updated.getCompanyName());
        if (updated.getJobProfile() != null) d.setJobProfile(updated.getJobProfile());
        if (updated.getPackageLpa() != null) d.setPackageLpa(updated.getPackageLpa());
        if (updated.getLocation() != null) d.setLocation(updated.getLocation());
        if (updated.getCompanyType() != null) d.setCompanyType(updated.getCompanyType());
        if (updated.getRequiredSkills() != null) d.setRequiredSkills(updated.getRequiredSkills());
        if (updated.getMinCgpa() != null) d.setMinCgpa(updated.getMinCgpa());
        if (updated.getEligibilityCriteria() != null) d.setEligibilityCriteria(updated.getEligibilityCriteria());
        if (updated.getDeadline() != null) d.setDeadline(updated.getDeadline());
        if (updated.getInterviewDate() != null) d.setInterviewDate(updated.getInterviewDate());
        if (updated.getDriveStatus() != null) d.setDriveStatus(updated.getDriveStatus());

        return ResponseEntity.ok(drives.save(d));
    }

    @Transactional
    @DeleteMapping("/drives/{id}")
    public ResponseEntity<?> deleteDrive(
            @RequestHeader(value = "X-Actor-Email", required = false) String actorEmail,
            @RequestHeader(value = "X-Owner-Token", required = false) String ownerToken,
            @PathVariable Long id) {
        if (!isTpoOrOwnerActor(actorEmail, ownerToken)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Only approved TPOs can delete campus drives."));
        }
        if (!drives.existsById(id)) return ResponseEntity.notFound().build();
        applications.deleteAllByDriveId(id);
        drives.deleteById(id);
        return ResponseEntity.ok(Map.of("message", "Drive deleted successfully"));
    }

    @GetMapping("/drives/{id}/pdf")
    public void drivePdf(@PathVariable Long id, HttpServletResponse response) throws IOException {
        OnCampusDrive d = drives.findById(id).orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(HttpStatus.NOT_FOUND, "Drive not found"));
        response.setContentType("application/pdf");
        response.setHeader("Content-Disposition", "attachment; filename=drive_details.pdf");
        pdf.generateDriveReport(d, response.getOutputStream());
    }

    // ---------- Drive Applications Endpoints ----------
    @GetMapping("/applications")
    public List<DriveApplication> getApplications(
            @RequestHeader(value = "X-Actor-Email", required = false) String actorEmail,
            @RequestHeader(value = "X-Owner-Token", required = false) String ownerToken,
            @RequestParam(required = false) Long driveId,
            @RequestParam(required = false) String studentEmail) {
        boolean ownerViewer = isOwnerViewer(actorEmail, ownerToken);
        List<DriveApplication> base;
        if (driveId != null) base = applications.findByDriveId(driveId);
        else if (studentEmail != null && !studentEmail.isBlank()) base = applications.findByStudentEmailIgnoreCase(studentEmail.trim());
        else base = applications.findAll();

        if (ownerViewer) return base;
        return base.stream()
            .filter(a -> !isOwnerEmail(a.getStudentEmail()))
            .toList();
    }

    @PostMapping("/applications")
    public ResponseEntity<?> applyToDrive(
            @RequestHeader(value = "X-Actor-Email", required = false) String actorEmail,
            @RequestHeader(value = "X-Owner-Token", required = false) String ownerToken,
            @RequestBody Map<String, Object> payload) {
        Object driveIdObj = payload.get("driveId");
        String studentEmail = (String) payload.get("studentEmail");
        if (driveIdObj == null || studentEmail == null || studentEmail.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "driveId and studentEmail are required"));
        }

        Long driveId = Long.parseLong(driveIdObj.toString());
        String email = studentEmail.toLowerCase().trim();
        if (isOwnerEmail(email) && !isOwnerViewer(actorEmail, ownerToken)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Not authorized"));
        }

        Optional<OnCampusDrive> driveOpt = drives.findById(driveId);
        if (driveOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Drive not found"));
        }
        if (applications.findByDriveIdAndStudentEmailIgnoreCase(driveId, email).isPresent()) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", "Already applied to this drive"));
        }

        OnCampusDrive drive = driveOpt.get();
        DriveApplication app = new DriveApplication();
        app.setDriveId(driveId);
        app.setCompanyName(drive.getCompanyName());
        app.setJobProfile(drive.getJobProfile());
        app.setStudentEmail(email);
        app.setStudentName((String) payload.getOrDefault("studentName", "Student"));
        app.setStudentBranch((String) payload.getOrDefault("studentBranch", ""));
        if (payload.get("studentCgpa") != null && !payload.get("studentCgpa").toString().isBlank()) {
            try {
                app.setStudentCgpa(Double.parseDouble(payload.get("studentCgpa").toString()));
            } catch (Exception ignored) {}
        }
        app.setStatus("Under Review");
        app.setAppliedAt(LocalDateTime.now());

        return ResponseEntity.status(201).body(applications.save(app));
    }

    @PatchMapping("/applications/{id}/status")
    public ResponseEntity<?> updateApplicationStatus(
            @RequestHeader(value = "X-Actor-Email", required = false) String actorEmail,
            @RequestHeader(value = "X-Owner-Token", required = false) String ownerToken,
            @PathVariable Long id,
            @RequestBody Map<String, String> payload) {
        if (!isTpoOrOwnerActor(actorEmail, ownerToken)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Only approved TPOs can update applicant statuses."));
        }
        Optional<DriveApplication> opt = applications.findById(id);
        if (opt.isEmpty()) return ResponseEntity.notFound().build();
        DriveApplication app = opt.get();
        if (isOwnerEmail(app.getStudentEmail()) && !isOwnerViewer(actorEmail, ownerToken)) {
            return ResponseEntity.notFound().build();
        }

        String status = payload.get("status");
        if (status == null || status.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "status is required"));
        }

        app.setStatus(status.trim());
        return ResponseEntity.ok(applications.save(app));
    }

    @DeleteMapping("/applications/{id}")
    public ResponseEntity<?> deleteApplication(
            @RequestHeader(value = "X-Actor-Email", required = false) String actorEmail,
            @RequestHeader(value = "X-Owner-Token", required = false) String ownerToken,
            @PathVariable Long id) {
        Optional<DriveApplication> opt = applications.findById(id);
        if (opt.isEmpty()) return ResponseEntity.notFound().build();
        if (isOwnerEmail(opt.get().getStudentEmail()) && !isOwnerViewer(actorEmail, ownerToken)) {
            return ResponseEntity.notFound().build();
        }
        applications.deleteById(id);
        return ResponseEntity.ok(Map.of("message", "Application withdrawn"));
    }

    // ---------- TPO Notices Endpoints ----------
    @GetMapping("/notices")
    public List<TpoNotice> getNotices() {
        return notices.findAllByOrderByCreatedAtDesc();
    }

    @PostMapping("/notices")
    public ResponseEntity<?> createNotice(
            @RequestHeader(value = "X-Actor-Email", required = false) String actorEmail,
            @RequestHeader(value = "X-Owner-Token", required = false) String ownerToken,
            @RequestBody Map<String, String> payload) {
        if (!isTpoOrOwnerActor(actorEmail, ownerToken)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Only approved TPOs can broadcast notices."));
        }
        String title = payload.get("title");
        String message = payload.get("message");
        if (title == null || title.isBlank() || message == null || message.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Title and message are required"));
        }

        TpoNotice n = new TpoNotice();
        n.setTitle(title.trim());
        n.setMessage(message.trim());
        n.setCategory(payload.getOrDefault("category", "Drive Update"));
        n.setPostedBy(payload.getOrDefault("postedBy", "TPO Cell"));
        n.setCreatedAt(LocalDateTime.now());
        return ResponseEntity.status(201).body(notices.save(n));
    }

    @DeleteMapping("/notices/{id}")
    public ResponseEntity<?> deleteNotice(
            @RequestHeader(value = "X-Actor-Email", required = false) String actorEmail,
            @RequestHeader(value = "X-Owner-Token", required = false) String ownerToken,
            @PathVariable Long id) {
        if (!isTpoOrOwnerActor(actorEmail, ownerToken)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Only approved TPOs can delete notices."));
        }
        if (!notices.existsById(id)) return ResponseEntity.notFound().build();
        notices.deleteById(id);
        return ResponseEntity.ok(Map.of("message", "Notice deleted"));
    }

    // ---------- Super Admin Portal Endpoints ----------
    @GetMapping("/admin/stats")
    public Map<String, Object> getAdminStats(
            @RequestHeader(value = "X-Actor-Email", required = false) String actorEmail,
            @RequestHeader(value = "X-Owner-Token", required = false) String ownerToken) {
        boolean ownerViewer = isOwnerViewer(actorEmail, ownerToken);
        List<User> allUsers = users.findAll().stream()
            .filter(u -> ownerViewer || !isProtectedOwner(u))
            .toList();
        long totalStudents = allUsers.stream()
            .filter(u -> u.getRoles().stream().anyMatch(r -> "ROLE_STUDENT".equals(r.getName())))
            .count();
        List<User> allTpos = allUsers.stream()
            .filter(u -> u.getRoles().stream().anyMatch(r -> "ROLE_TPO".equals(r.getName())))
            .toList();
        long pendingTpos = allTpos.stream().filter(u -> "PENDING".equalsIgnoreCase(u.getAccountStatus())).count();
        long approvedTpos = allTpos.stream().filter(u -> "APPROVED".equalsIgnoreCase(u.getAccountStatus())).count();
        long totalSuperAdmins = allUsers.stream()
            .filter(u -> isProtectedOwner(u) || u.getRoles().stream().anyMatch(r -> "ROLE_SUPER_ADMIN".equals(r.getName())))
            .count();
        long totalAdmins = allUsers.stream()
            .filter(u -> !isProtectedOwner(u)
                && u.getRoles().stream().anyMatch(r -> "ROLE_ADMIN".equals(r.getName()))
                && u.getRoles().stream().noneMatch(r -> "ROLE_SUPER_ADMIN".equals(r.getName())))
            .count();

        List<OnCampusDrive> allDrives = drives.findAll();
        long openDrives = allDrives.stream()
            .filter(d -> d.getDriveStatus() == null || "OPEN".equalsIgnoreCase(d.getDriveStatus()))
            .count();
        List<DriveApplication> visibleApps = applications.findAll().stream()
            .filter(a -> ownerViewer || !isOwnerEmail(a.getStudentEmail()))
            .toList();
        long selectedCount = visibleApps.stream()
            .filter(a -> "Selected".equalsIgnoreCase(a.getStatus()))
            .count();

        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("totalUsers", allUsers.size());
        stats.put("totalStudents", totalStudents);
        stats.put("pendingTpos", pendingTpos);
        stats.put("approvedTpos", approvedTpos);
        stats.put("totalAdmins", totalAdmins);
        stats.put("totalSuperAdmins", totalSuperAdmins);
        stats.put("totalDrives", allDrives.size());
        stats.put("openDrives", openDrives);
        stats.put("totalApplications", visibleApps.size());
        stats.put("selectedCount", selectedCount);
        stats.put("totalNotices", notices.count());
        return stats;
    }

    @GetMapping("/admin/tpo-requests")
    public List<Map<String, Object>> getTpoRequests(
            @RequestHeader(value = "X-Actor-Email", required = false) String actorEmail,
            @RequestHeader(value = "X-Owner-Token", required = false) String ownerToken) {
        boolean ownerViewer = isOwnerViewer(actorEmail, ownerToken);
        return users.findAll().stream()
            .filter(u -> ownerViewer || !isProtectedOwner(u))
            .filter(u -> u.getRoles().stream().anyMatch(r -> "ROLE_TPO".equals(r.getName())))
            .sorted(Comparator.comparingInt(u -> "PENDING".equalsIgnoreCase(u.getAccountStatus()) ? 0 : 1))
            .map(u -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", u.getId());
                m.put("name", u.getFullName() != null ? u.getFullName() : "TPO Officer");
                m.put("email", u.getEmail());
                m.put("collegeUid", u.getCollegeUid() != null ? u.getCollegeUid() : "");
                m.put("accountStatus", u.getAccountStatus());
                m.put("emailVerified", u.isEmailVerified());
                return m;
            })
            .toList();
    }

    @PatchMapping("/admin/tpo-requests/{id}/status")
    public ResponseEntity<?> updateTpoRequestStatus(
            @RequestHeader(value = "X-Actor-Email", required = false) String actorEmail,
            @RequestHeader(value = "X-Owner-Token", required = false) String ownerToken,
            @PathVariable Long id,
            @RequestBody Map<String, String> payload) {
        if (!isAdminOrOwnerActor(actorEmail, ownerToken)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin access required."));
        }
        Optional<User> opt = users.findById(id);
        if (opt.isEmpty()) return ResponseEntity.notFound().build();

        User u = opt.get();
        if (isProtectedOwner(u)) {
            if (!isOwnerViewer(actorEmail, ownerToken)) return ResponseEntity.notFound().build();
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(Map.of("error", "Owner Super Admin account cannot be modified."));
        }

        String status = payload.get("status");
        if (status == null || !List.of("APPROVED", "REJECTED", "PENDING").contains(status.toUpperCase().trim())) {
            return ResponseEntity.badRequest().body(Map.of("error", "Status must be APPROVED, REJECTED, or PENDING"));
        }

        u.setAccountStatus(status.toUpperCase().trim());
        users.save(u);
        return ResponseEntity.ok(Map.of(
            "message", "TPO account status updated to " + u.getAccountStatus(),
            "id", u.getId(),
            "email", u.getEmail(),
            "accountStatus", u.getAccountStatus()
        ));
    }

    @PatchMapping("/admin/users/{id}/role")
    public ResponseEntity<?> updateUserRole(
            @PathVariable Long id,
            @RequestHeader(value = "X-Actor-Email", required = false) String actorHeader,
            @RequestHeader(value = "X-Owner-Token", required = false) String ownerToken,
            @RequestBody Map<String, String> payload) {
        String actorEmail = actorHeader != null && !actorHeader.isBlank() ? actorHeader : payload.get("actorEmail");
        if (!isAdminOrOwnerActor(actorEmail, ownerToken)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin access required."));
        }
        Optional<User> opt = users.findById(id);
        if (opt.isEmpty()) return ResponseEntity.notFound().build();

        User targetUser = opt.get();
        if (isProtectedOwner(targetUser)) {
            if (!isOwnerViewer(actorEmail, ownerToken)) return ResponseEntity.notFound().build();
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(Map.of("error", "Primary Super Admin email cannot be modified or demoted."));
        }

        String roleName = payload.get("role");
        if (roleName == null || !List.of("ROLE_STUDENT", "ROLE_TPO", "ROLE_ADMIN", "ROLE_SUPER_ADMIN").contains(roleName.trim())) {
            return ResponseEntity.badRequest().body(Map.of("error", "Role must be ROLE_STUDENT, ROLE_TPO, ROLE_ADMIN, or ROLE_SUPER_ADMIN"));
        }
        String nextRole = roleName.trim();

        boolean requiresSuperAdmin = "ROLE_ADMIN".equals(nextRole)
            || "ROLE_SUPER_ADMIN".equals(nextRole)
            || hasPrivilegedAdminRole(targetUser);

        if (requiresSuperAdmin && !isSuperAdminActor(actorEmail, ownerToken)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(Map.of("error", "Only a Super Admin can create or modify Admin and Super Admin accounts."));
        }

        Role role = roleRepo.findByName(nextRole).orElseGet(() -> roleRepo.save(new Role(nextRole)));
        targetUser.setRoles(new HashSet<>(Set.of(role)));
        if ("ROLE_TPO".equals(nextRole) || "ROLE_ADMIN".equals(nextRole) || "ROLE_SUPER_ADMIN".equals(nextRole)) {
            targetUser.setAccountStatus("APPROVED");
        }
        users.save(targetUser);
        return ResponseEntity.ok(Map.of("message", "User role updated", "id", targetUser.getId(), "role", role.getName()));
    }

    @Transactional
    @DeleteMapping("/admin/users/{id}")
    public ResponseEntity<?> adminDeleteUser(
            @PathVariable Long id,
            @RequestHeader(value = "X-Actor-Email", required = false) String actorHeader,
            @RequestHeader(value = "X-Owner-Token", required = false) String ownerToken,
            @RequestParam(value = "actorEmail", required = false) String actorParam) {
        String actorEmail = actorHeader != null && !actorHeader.isBlank() ? actorHeader : actorParam;
        if (!isAdminOrOwnerActor(actorEmail, ownerToken)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin access required."));
        }
        Optional<User> opt = users.findById(id);
        if (opt.isEmpty()) return ResponseEntity.notFound().build();

        User targetUser = opt.get();
        if (isProtectedOwner(targetUser)) {
            if (!isOwnerViewer(actorEmail, ownerToken)) return ResponseEntity.notFound().build();
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(Map.of("error", "Primary Super Admin email (" + OWNER_SUPER_ADMIN_EMAIL + ") cannot be removed."));
        }

        if (hasPrivilegedAdminRole(targetUser) && !isSuperAdminActor(actorEmail, ownerToken)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(Map.of("error", "Only a Super Admin can remove an Admin or Super Admin account."));
        }

        applications.deleteAllByStudentEmailIgnoreCase(targetUser.getEmail());
        documents.deleteAllByStudentEmailIgnoreCase(targetUser.getEmail());
        users.delete(targetUser);
        return ResponseEntity.ok(Map.of("message", "User deleted", "email", targetUser.getEmail()));
    }

    // ---------- Skills & Roles Endpoints ----------
    @GetMapping("/skills/roles")
    public List<JobRole> getRoles() {
        return roles.findAll();
    }

    @GetMapping("/skills/roles/{title}")
    public ResponseEntity<JobRole> getRole(@PathVariable String title) {
        JobRole r = roles.findByRoleTitle(title);
        return r == null ? ResponseEntity.notFound().build() : ResponseEntity.ok(r);
    }

    @PostMapping("/admin/skills/roles")
    public ResponseEntity<?> createRole(
            @RequestHeader(value = "X-Actor-Email", required = false) String actorEmail,
            @RequestHeader(value = "X-Owner-Token", required = false) String ownerToken,
            @RequestBody JobRole role) {
        if (!isAdminOrOwnerActor(actorEmail, ownerToken)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Admin access required."));
        }
        return ResponseEntity.status(201).body(roles.save(role));
    }

    // ---------- PrepGuide AI Endpoints ----------
    @GetMapping("/ai/prepguide/context")
    public Map<String, Object> getPrepContext(
            @RequestHeader(value = "X-Actor-Email", required = false) String actorEmail,
            @RequestHeader(value = "X-Owner-Token", required = false) String ownerToken,
            @RequestParam(required = false) String studentEmail,
            @RequestParam(required = false) Long driveId) {
        boolean allowProfile = !isOwnerEmail(studentEmail) || isOwnerViewer(actorEmail, ownerToken);
        return prepGuide.buildStudentContext(studentEmail, driveId, allowProfile);
    }

    @PostMapping("/ai/prepguide/chat")
    @SuppressWarnings("unchecked")
    public ResponseEntity<?> prepGuideChat(
            @RequestHeader(value = "X-Actor-Email", required = false) String actorEmail,
            @RequestHeader(value = "X-Owner-Token", required = false) String ownerToken,
            @RequestBody Map<String, Object> payload) {
        String message = asNullableString(payload.get("message"));
        if (message == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "Message cannot be empty"));
        }
        if (message.length() > 2500) {
            return ResponseEntity.badRequest().body(Map.of("error", "Message is too long (max 2500 characters)"));
        }

        String studentEmail = asNullableString(payload.get("studentEmail"));
        String mode = asNullableString(payload.get("mode"));
        String topic = asNullableString(payload.get("topic"));
        Long driveId = null;
        Object driveIdObj = payload.get("driveId");
        if (driveIdObj != null && !driveIdObj.toString().isBlank()) {
            try { driveId = Long.parseLong(driveIdObj.toString()); } catch (Exception ignored) {}
        }

        List<Map<String, String>> history = new ArrayList<>();
        Object rawHist = payload.get("history");
        if (rawHist instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> m) {
                    Object role = m.get("role");
                    Object text = m.get("text");
                    if (role != null && text != null) {
                        history.add(Map.of("role", role.toString(), "text", text.toString()));
                    }
                }
            }
        }

        boolean allowProfile = !isOwnerEmail(studentEmail) || isOwnerViewer(actorEmail, ownerToken);
        return ResponseEntity.ok(prepGuide.chat(studentEmail, driveId, mode, topic, message, history, allowProfile));
    }

    @PostMapping("/ai/prepguide/generate")
    public ResponseEntity<?> generatePracticeQuestions(
            @RequestHeader(value = "X-Actor-Email", required = false) String actorEmail,
            @RequestHeader(value = "X-Owner-Token", required = false) String ownerToken,
            @RequestBody Map<String, Object> payload) {
        String studentEmail = asNullableString(payload.get("studentEmail"));
        String category = asNullableString(payload.get("category"));
        String difficulty = asNullableString(payload.get("difficulty"));
        Long driveId = null;
        Object driveIdObj = payload.get("driveId");
        if (driveIdObj != null && !driveIdObj.toString().isBlank()) {
            try { driveId = Long.parseLong(driveIdObj.toString()); } catch (Exception ignored) {}
        }

        boolean allowProfile = !isOwnerEmail(studentEmail) || isOwnerViewer(actorEmail, ownerToken);
        return ResponseEntity.ok(prepGuide.generatePracticeSet(studentEmail, driveId, category, difficulty, allowProfile));
    }
}
