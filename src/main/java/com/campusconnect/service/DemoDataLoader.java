package com.campusconnect.service;

import com.campusconnect.model.*;
import com.campusconnect.repository.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.Set;

@Component
public class DemoDataLoader implements CommandLineRunner {
    private final DriveRepository drives;
    private final JobRoleRepository roles;
    private final UserRepository users;
    private final RoleRepository roleRepo;
    private final DriveApplicationRepository applications;
    private final TpoNoticeRepository notices;
    private final PasswordEncoder passwordEncoder;

    @Value("${campskil.seed-demo:true}")
    private boolean seedDemo;

    @Value("${campskil.owner.password:}")
    private String configuredOwnerPassword;

    public DemoDataLoader(DriveRepository d, JobRoleRepository r, UserRepository u, RoleRepository roleRepo,
                          DriveApplicationRepository applications, TpoNoticeRepository notices,
                          PasswordEncoder passwordEncoder) {
        this.drives = d;
        this.roles = r;
        this.users = u;
        this.roleRepo = roleRepo;
        this.applications = applications;
        this.notices = notices;
        this.passwordEncoder = passwordEncoder;
    }

    @Override
    public void run(String... args) {
        Role studentRole = roleRepo.findByName("ROLE_STUDENT").orElseGet(() -> roleRepo.save(new Role("ROLE_STUDENT")));
        Role adminRole = roleRepo.findByName("ROLE_ADMIN").orElseGet(() -> roleRepo.save(new Role("ROLE_ADMIN")));
        Role superAdminRole = roleRepo.findByName("ROLE_SUPER_ADMIN").orElseGet(() -> roleRepo.save(new Role("ROLE_SUPER_ADMIN")));
        Role tpoRole = roleRepo.findByName("ROLE_TPO").orElseGet(() -> roleRepo.save(new Role("ROLE_TPO")));

        if (roles.count() == 0) {
            JobRole a = new JobRole();
            a.setRoleTitle("Software Developer");
            a.setSkills(Set.of(new Skill("Java", "Technical"), new Skill("Data Structures", "Technical"), new Skill("SQL", "Technical"), new Skill("Communication", "Soft skill")));
            roles.save(a);

            JobRole b = new JobRole();
            b.setRoleTitle("Data Analyst");
            b.setSkills(Set.of(new Skill("SQL", "Technical"), new Skill("Excel", "Technical"), new Skill("Statistics", "Technical"), new Skill("Communication", "Soft skill")));
            roles.save(b);
        }

        if (users.findByEmail("prathameshajit1509@gmail.com").isEmpty()) {
            User ownerSuperAdmin = new User();
            ownerSuperAdmin.setEmail("prathameshajit1509@gmail.com");
            if (configuredOwnerPassword != null && !configuredOwnerPassword.isBlank()) {
                ownerSuperAdmin.setPassword(passwordEncoder.encode(configuredOwnerPassword.trim()));
            } else {
                ownerSuperAdmin.setPassword("DEV_OWNER_MANAGED");
            }
            ownerSuperAdmin.setFullName("Prathamesh (Owner)");
            ownerSuperAdmin.setPhoneNumber("9999999999");
            ownerSuperAdmin.setDegree("Administration");
            ownerSuperAdmin.setEmailVerified(true);
            ownerSuperAdmin.setAccountStatus("APPROVED");
            ownerSuperAdmin.setRoles(Set.of(superAdminRole));
            users.save(ownerSuperAdmin);
        }

        if (!seedDemo) {
            return;
        }

        if (drives.count() == 0) {
            OnCampusDrive a = new OnCampusDrive();
            a.setCompanyName("Google India");
            a.setJobProfile("Software Engineer (SDE-1)");
            a.setPackageLpa("24 LPA");
            a.setLocation("Bangalore / Hyderabad");
            a.setCompanyType("Product-Based");
            a.setRequiredSkills("React, Node.js, Python, DSA");
            a.setMinCgpa(8.0);
            a.setEligibilityCriteria("B.Tech CSE/IT final-year students with 8.0+ CGPA and zero active backlogs");
            a.setDeadline(LocalDate.now().plusDays(7));
            a.setInterviewDate(LocalDate.now().plusDays(14));
            a.setDriveStatus("OPEN");
            drives.save(a);

            OnCampusDrive b = new OnCampusDrive();
            b.setCompanyName("Microsoft");
            b.setJobProfile("Data Analyst");
            b.setPackageLpa("18 LPA");
            b.setLocation("Noida / Bangalore");
            b.setCompanyType("Product-Based");
            b.setRequiredSkills("SQL, Python, PowerBI");
            b.setMinCgpa(7.5);
            b.setEligibilityCriteria("Final-year B.Tech students across CSE, IT & ECE with strong analytical skills");
            b.setDeadline(LocalDate.now().plusDays(10));
            b.setInterviewDate(LocalDate.now().plusDays(21));
            b.setDriveStatus("OPEN");
            drives.save(b);

            OnCampusDrive c = new OnCampusDrive();
            c.setCompanyName("Razorpay");
            c.setJobProfile("Backend Engineer");
            c.setPackageLpa("20 LPA");
            c.setLocation("Bangalore");
            c.setCompanyType("Startup / Fintech");
            c.setRequiredSkills("Java, Spring Boot, MySQL, System Design");
            c.setMinCgpa(7.0);
            c.setEligibilityCriteria("Final-year students proficient in backend APIs and relational databases");
            c.setDeadline(LocalDate.now().plusDays(12));
            c.setInterviewDate(LocalDate.now().plusDays(24));
            c.setDriveStatus("OPEN");
            drives.save(c);
        }

        if (users.findByEmail("student@campusconnect.com").isEmpty()) {
            User demoStudent = new User();
            demoStudent.setEmail("student@campusconnect.com");
            demoStudent.setPassword(passwordEncoder.encode("password123"));
            demoStudent.setFullName("Demo Student");
            demoStudent.setPhoneNumber("9876543210");
            demoStudent.setDegree("B.Tech");
            demoStudent.setBranch("CSE");
            demoStudent.setCgpa(8.8);
            demoStudent.setGraduationYear(2026);
            demoStudent.setTechnicalSkills("Java, Spring Boot, MySQL, React");
            demoStudent.setProjectsDescription("CampSkil placement management system");
            demoStudent.setEmailVerified(true);
            demoStudent.setAccountStatus("APPROVED");
            demoStudent.setCollegeUid("2022000100001234");
            demoStudent.setRoles(Set.of(studentRole));
            users.save(demoStudent);
        }

        if (users.findByEmail("tpo@campskil.com").isEmpty()) {
            User demoTpo = new User();
            demoTpo.setEmail("tpo@campskil.com");
            demoTpo.setPassword(passwordEncoder.encode("tpo123"));
            demoTpo.setFullName("Training & Placement Officer");
            demoTpo.setPhoneNumber("9876543212");
            demoTpo.setDegree("Placement Cell");
            demoTpo.setBranch("Administration");
            demoTpo.setEmailVerified(true);
            demoTpo.setAccountStatus("APPROVED");
            demoTpo.setCollegeUid("TPO001");
            demoTpo.setRoles(Set.of(tpoRole));
            users.save(demoTpo);
        }

        if (users.findByEmail("admin@campusconnect.com").isEmpty()) {
            User demoAdmin = new User();
            demoAdmin.setEmail("admin@campusconnect.com");
            demoAdmin.setPassword(passwordEncoder.encode("admin123"));
            demoAdmin.setFullName("Campus Admin");
            demoAdmin.setPhoneNumber("9876543211");
            demoAdmin.setDegree("Administration");
            demoAdmin.setEmailVerified(true);
            demoAdmin.setAccountStatus("APPROVED");
            demoAdmin.setRoles(Set.of(adminRole));
            users.save(demoAdmin);
        }

        if (applications.count() == 0) {
            drives.findAll().stream().findFirst().ifPresent(firstDrive -> {
                DriveApplication app = new DriveApplication();
                app.setDriveId(firstDrive.getId());
                app.setCompanyName(firstDrive.getCompanyName());
                app.setJobProfile(firstDrive.getJobProfile());
                app.setStudentEmail("student@campusconnect.com");
                app.setStudentName("Demo Student");
                app.setStudentBranch("CSE");
                app.setStudentCgpa(8.8);
                app.setStatus("Shortlisted (OA Sent)");
                applications.save(app);
            });
        }

        if (notices.count() == 0) {
            TpoNotice n1 = new TpoNotice();
            n1.setTitle("Google India Drive - OA Links Sent");
            n1.setMessage("Shortlisted candidates must complete the Online Assessment before Friday 11:59 PM.");
            n1.setCategory("Important");
            n1.setPostedBy("TPO Cell");
            notices.save(n1);

            TpoNotice n2 = new TpoNotice();
            n2.setTitle("ATS Resume Verification Mandatory");
            n2.setMessage("Ensure your latest verified resume and semester marksheets are updated in Credentials before applying.");
            n2.setCategory("Schedule");
            n2.setPostedBy("TPO Cell");
            notices.save(n2);
        }
    }
}
