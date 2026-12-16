package com.open.spring.mvc.sprintretro;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.open.spring.mvc.groups.ClassGroupMembershipService;
import com.open.spring.mvc.person.Person;
import com.open.spring.mvc.person.PersonJpaRepository;

/**
 * Sprint reflections: teachers open sprints, students reflect on each with the Ground 0 items
 * (SprintRetroTemplate), and teachers add their own rank and comment beside each item.
 *
 * Ranks run 1 to MAX_RANK; 0 or a missing rank means not entered. A student sees the teacher's
 * part of their own reflection, and their ranks across their sprints for the growth chart.
 *
 * A sprint may be for one class (its course, one of courses.class-groups such as CSA) or, with no
 * course, for every class. A student sees the sprints for every class, the sprints for the classes
 * on their profile (their course-group memberships), and any sprint they have already reflected on,
 * so changing class never hides their work. Teachers and admins see every sprint.
 */
@Service
public class SprintRetroService {

    static final int MAX_NAME = 100;
    static final int MAX_TEXT = 2000;
    static final int MAX_COMMENT = 1000;

    /** What the student enters: a rank per item id and text per section or prompt key. Older rows may also hold checklist ticks, which are ignored. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record StudentPart(Map<String, Integer> ranks, Map<String, String> text) {
        static StudentPart empty() {
            return new StudentPart(Map.of(), Map.of());
        }
    }

    /** What the teacher enters: a rank and a comment per item id (comments may also name a section key) and an overall comment. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record TeacherPart(Map<String, Integer> ranks, Map<String, String> comments, String overall) {
        static TeacherPart empty() {
            return new TeacherPart(Map.of(), Map.of(), null);
        }
    }

    /** One sprint as the school calendar defines it (_data/school_calendar.yml in Pages); course is null for every class. */
    public record CalendarSprint(String name, LocalDate startDate, LocalDate endDate, String course) {
    }

    /** A sprint as the API returns it; course is null when the sprint is for every class. */
    public record SprintView(Long id, String name, LocalDate startDate, LocalDate endDate, String course) {
        static SprintView of(SprintRetroEntity e) {
            return new SprintView(e.getId(), e.getName(), e.getStartDate(), e.getEndDate(), e.getCourse());
        }
    }

    /** One student's reflection on one sprint, with the teacher's part. Timestamps are null until that side saves. */
    public record ReflectionView(SprintView sprint, Long personId, String personName, StudentPart student,
            LocalDateTime updatedAt, TeacherPart teacher, LocalDateTime teacherUpdatedAt, String teacherName) {
    }

    /** A row of the teacher's list of students for a sprint. */
    public record RosterRow(Long personId, String name, String uid, int ranked, boolean submitted, boolean reviewed,
            LocalDateTime updatedAt) {
    }

    /** One item's ranks across the sprints of Progress; null where nothing was entered. */
    public record ItemProgress(String id, String area, String section, List<Integer> self, List<Integer> teacher) {
    }

    /**
     * A student's year: the sprints in order and, lined up with them, each item's self and
     * teacher ranks, the student's written text and the teacher's overall comment.
     */
    public record Progress(List<SprintView> sprints, List<ItemProgress> items, List<Map<String, String>> text,
            List<String> teacherOverall) {
    }

    /** Thrown when a request breaks a rule; the message says which, for the API to return. */
    public static class InvalidRetroException extends RuntimeException {
        public InvalidRetroException(String message) {
            super(message);
        }
    }

    /** Thrown when a sprint cannot be deleted because students have reflected on it. */
    public static class SprintInUseException extends RuntimeException {
        public SprintInUseException(String message) {
            super(message);
        }
    }

    private final SprintRetroJpaRepository sprintRepository;
    private final SprintReflectionJpaRepository reflectionRepository;
    private final PersonJpaRepository personRepository;
    private final ClassGroupMembershipService classes;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    @Autowired
    public SprintRetroService(SprintRetroJpaRepository sprintRepository, SprintReflectionJpaRepository reflectionRepository,
            PersonJpaRepository personRepository, ClassGroupMembershipService classes) {
        this(sprintRepository, reflectionRepository, personRepository, classes, new ObjectMapper(), Clock.systemDefaultZone());
    }

    SprintRetroService(SprintRetroJpaRepository sprintRepository, SprintReflectionJpaRepository reflectionRepository,
            PersonJpaRepository personRepository, ClassGroupMembershipService classes, ObjectMapper objectMapper, Clock clock) {
        this.sprintRepository = sprintRepository;
        this.reflectionRepository = reflectionRepository;
        this.personRepository = personRepository;
        this.classes = classes;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    /** Teachers and admins create sprints and give feedback. */
    public static boolean isTeacher(Person person) {
        return person.hasRole("ROLE_TEACHER") || person.hasRole("ROLE_ADMIN");
    }

    /** Every sprint, for teachers. */
    public List<SprintView> sprints() {
        return liveSprints().stream().map(SprintView::of).toList();
    }

    /** The sprints the person can reflect on: every sprint for a teacher, else see the class rules above. */
    @Transactional(readOnly = true)
    public List<SprintView> sprintsFor(Person person) {
        return visibleSprints(person).stream().map(SprintView::of).toList();
    }

    /** The configured classes a sprint can be for, such as CSA. */
    public List<String> classNames() {
        return classes.classGroupNames();
    }

    /** The classes on the person's profile. */
    @Transactional(readOnly = true)
    public List<String> classesOf(Person person) {
        return classes.classesOf(person);
    }

    /** Adds a sprint; one deleted earlier with the same class and name is brought back instead. */
    @Transactional
    public SprintView createSprint(Person teacher, String name, LocalDate startDate, LocalDate endDate, String course) {
        String clean = cleanCourse(course);
        String key = key(clean, trim(name));
        SprintRetroEntity sprint = sprintRepository.findAllByOrderByStartDateAscIdAsc().stream()
                .filter(s -> isDeleted(s) && key(s.getCourse(), s.getName()).equals(key))
                .findFirst().orElseGet(SprintRetroEntity::new);
        apply(sprint, name, startDate, endDate, clean);
        sprint.setDeleted(false);
        sprint.setCreatedBy(teacher);
        sprint.setCreatedAt(LocalDateTime.now(clock));
        return SprintView.of(sprintRepository.save(sprint));
    }

    /**
     * Makes the stored sprints match the school calendar, matching by class and name so
     * reflections stay attached, and returns every sprint. A row is written only when it is new or
     * its dates moved. Sprints the calendar does not list are left alone so no student work is lost,
     * and a sprint a teacher deleted stays deleted.
     */
    @Transactional
    public List<SprintView> syncCalendar(Person teacher, List<CalendarSprint> calendar) {
        if (calendar == null || calendar.isEmpty()) {
            throw new InvalidRetroException("the calendar lists no sprints");
        }
        Map<String, SprintRetroEntity> byKey = new LinkedHashMap<>();
        // Live sprints first, so a deleted one never hides a live one of the same class and name.
        sprintRepository.findAllByOrderByStartDateAscIdAsc().stream()
                .sorted(Comparator.comparing(SprintRetroService::isDeleted))
                .forEach(sprint -> byKey.putIfAbsent(key(sprint.getCourse(), sprint.getName()), sprint));
        for (CalendarSprint entry : calendar) {
            String name = trim(entry.name());
            String course = cleanCourse(entry.course());
            SprintRetroEntity existing = name == null ? null : byKey.get(key(course, name));
            if (existing == null) {
                createSprint(teacher, entry.name(), entry.startDate(), entry.endDate(), course);
            } else if (!isDeleted(existing) && (!Objects.equals(existing.getStartDate(), entry.startDate())
                    || !Objects.equals(existing.getEndDate(), entry.endDate()))) {
                apply(existing, entry.name(), entry.startDate(), entry.endDate(), course);
                sprintRepository.save(existing);
            }
        }
        return sprints();
    }

    /** Renames, re-dates or changes the class of a sprint; empty when there is no sprint with that id. */
    @Transactional
    public Optional<SprintView> updateSprint(Long id, String name, LocalDate startDate, LocalDate endDate, String course) {
        String clean = cleanCourse(course);
        return liveSprint(id).map(sprint -> {
            apply(sprint, name, startDate, endDate, clean);
            return SprintView.of(sprintRepository.save(sprint));
        });
    }

    /**
     * Deletes a sprint nobody has reflected on; false when there is no such sprint. A sprint with
     * reflections is refused so student work is never lost by accident. The row is only marked
     * deleted, or the next school calendar sync would add the sprint back.
     */
    @Transactional
    public boolean deleteSprint(Long id) {
        Optional<SprintRetroEntity> sprint = liveSprint(id);
        if (sprint.isEmpty()) {
            return false;
        }
        if (reflectionRepository.existsBySprint(sprint.get())) {
            throw new SprintInUseException("students have reflected on this sprint, so it cannot be deleted");
        }
        sprint.get().setDeleted(true);
        sprintRepository.save(sprint.get());
        return true;
    }

    /**
     * The person's reflection on a sprint, blank when they have not started it; empty when there is
     * no such sprint or it is for a class they are not in.
     */
    @Transactional(readOnly = true)
    public Optional<ReflectionView> reflection(Long sprintId, Person person) {
        return liveSprint(sprintId).flatMap(sprint -> {
            SprintReflectionEntity reflection = reflectionRepository.findBySprintAndPerson(sprint, person).orElse(null);
            if (reflection == null && !forTheirClass(sprint, person)) {
                return Optional.empty();
            }
            return Optional.of(view(sprint, person, reflection));
        });
    }

    /** Replaces the student's part of their reflection; empty when there is no such sprint or it is for a class they are not in. */
    @Transactional
    public Optional<ReflectionView> saveStudentPart(Long sprintId, Person student, StudentPart part) {
        StudentPart clean = validate(part);
        return liveSprint(sprintId)
                .filter(sprint -> forTheirClass(sprint, student)
                        || reflectionRepository.findBySprintAndPerson(sprint, student).isPresent())
                .map(sprint -> {
            SprintReflectionEntity reflection = findOrCreate(sprint, student);
            reflection.setStudentData(write(clean));
            reflection.setUpdatedAt(LocalDateTime.now(clock));
            return view(sprint, student, reflectionRepository.save(reflection));
        });
    }

    /** Replaces the teacher's part of a student's reflection; empty when there is no such sprint. */
    @Transactional
    public Optional<ReflectionView> saveTeacherPart(Long sprintId, Person student, Person teacher, TeacherPart part) {
        TeacherPart clean = validate(part);
        return liveSprint(sprintId).map(sprint -> {
            SprintReflectionEntity reflection = findOrCreate(sprint, student);
            reflection.setTeacherData(write(clean));
            reflection.setTeacherUpdatedAt(LocalDateTime.now(clock));
            reflection.setTeacher(teacher);
            return view(sprint, student, reflectionRepository.save(reflection));
        });
    }

    /**
     * Every student the sprint is for (everyone, or the members of its class), and anyone else who
     * has a reflection on it, with whether they have submitted and been reviewed; empty when there
     * is no such sprint.
     */
    @Transactional(readOnly = true)
    public Optional<List<RosterRow>> roster(Long sprintId) {
        return liveSprint(sprintId).map(sprint -> {
            Map<Long, SprintReflectionEntity> byPerson = reflectionRepository.findBySprint(sprint).stream()
                    .collect(Collectors.toMap(r -> r.getPerson().getId(), Function.identity(), (a, b) -> a));
            Map<Long, Person> people = new LinkedHashMap<>();
            Set<Long> members = sprint.getCourse() == null ? null : classes.memberIdsOf(sprint.getCourse());
            personRepository.findPeopleWithRole("ROLE_STUDENT").stream()
                    .filter(p -> members == null || members.contains(p.getId()))
                    .forEach(p -> people.putIfAbsent(p.getId(), p));
            byPerson.values().forEach(r -> people.putIfAbsent(r.getPerson().getId(), r.getPerson()));
            return people.values().stream()
                    .map(person -> row(person, byPerson.get(person.getId())))
                    .sorted(Comparator.comparing((RosterRow row) -> !row.submitted())
                            .thenComparing(row -> row.name() == null ? "" : row.name().toLowerCase()))
                    .toList();
        });
    }

    /** The person's ranks and writing across the sprints they can reflect on, for the growth view. */
    @Transactional(readOnly = true)
    public Progress progress(Person person) {
        Map<Long, SprintReflectionEntity> bySprint = reflectionRepository.findByPerson(person).stream()
                .collect(Collectors.toMap(r -> r.getSprint().getId(), Function.identity(), (a, b) -> a));
        List<SprintRetroEntity> sprints = visibleSprints(person, bySprint.keySet());
        List<StudentPart> students = new ArrayList<>();
        List<TeacherPart> teachers = new ArrayList<>();
        for (SprintRetroEntity sprint : sprints) {
            SprintReflectionEntity reflection = bySprint.get(sprint.getId());
            students.add(readStudent(reflection));
            teachers.add(readTeacher(reflection));
        }
        List<ItemProgress> items = SprintRetroTemplate.itemIds().stream()
                .map(id -> new ItemProgress(id, SprintRetroTemplate.ITEMS.get(id).area(), SprintRetroTemplate.SECTION_OF.get(id),
                        students.stream().map(s -> s.ranks().get(id)).toList(),
                        teachers.stream().map(t -> t.ranks().get(id)).toList()))
                .toList();
        return new Progress(sprints.stream().map(SprintView::of).toList(), items,
                students.stream().map(StudentPart::text).toList(),
                teachers.stream().map(TeacherPart::overall).toList());
    }

    // ---------- validation ----------

    /** Checks a student's part and returns it with blanks and zero ranks removed. */
    static StudentPart validate(StudentPart part) {
        if (part == null) {
            throw new InvalidRetroException("reflection is required");
        }
        List<String> problems = new ArrayList<>();
        Map<String, Integer> ranks = cleanRanks(part.ranks(), problems);
        Map<String, String> text = new LinkedHashMap<>();
        if (part.text() != null) {
            part.text().forEach((key, value) -> {
                if (!SprintRetroTemplate.TEXT_KEYS.contains(key)) {
                    problems.add("unknown question " + key);
                    return;
                }
                String clean = trim(value);
                if (clean == null) {
                    return;
                }
                if (clean.length() > MAX_TEXT) {
                    problems.add("keep each answer to " + MAX_TEXT + " characters");
                }
                text.put(key, clean);
            });
        }
        throwIfAny(problems);
        return new StudentPart(ranks, text);
    }

    /** Checks a teacher's part and returns it with blanks and zero ranks removed. */
    static TeacherPart validate(TeacherPart part) {
        if (part == null) {
            throw new InvalidRetroException("feedback is required");
        }
        List<String> problems = new ArrayList<>();
        Map<String, Integer> ranks = cleanRanks(part.ranks(), problems);
        Map<String, String> comments = new LinkedHashMap<>();
        if (part.comments() != null) {
            part.comments().forEach((key, value) -> {
                if (!SprintRetroTemplate.ITEMS.containsKey(key) && !SprintRetroTemplate.TEXT_KEYS.contains(key)) {
                    problems.add("unknown item " + key);
                    return;
                }
                String clean = trim(value);
                if (clean == null) {
                    return;
                }
                if (clean.length() > MAX_COMMENT) {
                    problems.add("keep each comment to " + MAX_COMMENT + " characters");
                }
                comments.put(key, clean);
            });
        }
        String overall = trim(part.overall());
        if (overall != null && overall.length() > MAX_TEXT) {
            problems.add("keep the overall comment to " + MAX_TEXT + " characters");
        }
        throwIfAny(problems);
        return new TeacherPart(ranks, comments, overall);
    }

    private static Map<String, Integer> cleanRanks(Map<String, Integer> ranks, List<String> problems) {
        Map<String, Integer> clean = new LinkedHashMap<>();
        if (ranks == null) {
            return clean;
        }
        ranks.forEach((id, rank) -> {
            if (!SprintRetroTemplate.ITEMS.containsKey(id)) {
                problems.add("unknown item " + id);
            } else if (rank != null && (rank < 0 || rank > SprintRetroTemplate.MAX_RANK)) {
                problems.add(id + " needs a rank from 0 to " + SprintRetroTemplate.MAX_RANK);
            } else if (rank != null && rank > 0) {
                clean.put(id, rank);
            }
        });
        return clean;
    }

    private static boolean isDeleted(SprintRetroEntity sprint) {
        return Boolean.TRUE.equals(sprint.getDeleted());
    }

    /** Every sprint that is not deleted, in date order. */
    private List<SprintRetroEntity> liveSprints() {
        return sprintRepository.findAllByOrderByStartDateAscIdAsc().stream().filter(s -> !isDeleted(s)).toList();
    }

    private Optional<SprintRetroEntity> liveSprint(Long id) {
        return sprintRepository.findById(id).filter(s -> !isDeleted(s));
    }

    /** The sprints the person can reflect on, in date order. */
    private List<SprintRetroEntity> visibleSprints(Person person) {
        Set<Long> reflected = reflectionRepository.findByPerson(person).stream()
                .map(r -> r.getSprint().getId())
                .collect(Collectors.toSet());
        return visibleSprints(person, reflected);
    }

    private List<SprintRetroEntity> visibleSprints(Person person, Set<Long> reflected) {
        List<SprintRetroEntity> all = liveSprints();
        if (isTeacher(person)) {
            return all;
        }
        Set<String> theirs = Set.copyOf(classes.classesOf(person));
        return all.stream()
                .filter(sprint -> sprint.getCourse() == null || theirs.contains(sprint.getCourse())
                        || reflected.contains(sprint.getId()))
                .toList();
    }

    /** True when the sprint is for every class, for one of the person's classes, or the person is a teacher. */
    private boolean forTheirClass(SprintRetroEntity sprint, Person person) {
        return sprint.getCourse() == null || isTeacher(person) || classes.classesOf(person).contains(sprint.getCourse());
    }

    /** A class code in canonical form, or null for every class; refuses a class that is not configured. */
    private String cleanCourse(String course) {
        String clean = trim(course);
        if (clean == null) {
            return null;
        }
        String upper = clean.toUpperCase(Locale.ROOT);
        if (!classes.classGroupNames().contains(upper)) {
            throw new InvalidRetroException("unknown class " + clean + "; use one of " + String.join(", ", classes.classGroupNames()));
        }
        return upper;
    }

    private static String key(String course, String name) {
        return (course == null ? "" : course) + "|" + name;
    }

    private static void apply(SprintRetroEntity sprint, String name, LocalDate startDate, LocalDate endDate, String course) {
        List<String> problems = new ArrayList<>();
        String clean = trim(name);
        if (clean == null) {
            problems.add("give the sprint a name");
        } else if (clean.length() > MAX_NAME) {
            problems.add("keep the name to " + MAX_NAME + " characters");
        }
        if (startDate == null) {
            problems.add("pick a start date");
        } else if (endDate != null && endDate.isBefore(startDate)) {
            problems.add("the end date must be on or after the start date");
        }
        throwIfAny(problems);
        sprint.setName(clean);
        sprint.setStartDate(startDate);
        sprint.setEndDate(endDate);
        sprint.setCourse(course);
    }

    private static void throwIfAny(List<String> problems) {
        if (!problems.isEmpty()) {
            throw new InvalidRetroException(String.join("; ", problems.stream().distinct().toList()));
        }
    }

    // ---------- storage ----------

    private SprintReflectionEntity findOrCreate(SprintRetroEntity sprint, Person person) {
        return reflectionRepository.findBySprintAndPerson(sprint, person).orElseGet(() -> {
            SprintReflectionEntity created = new SprintReflectionEntity();
            created.setSprint(sprint);
            created.setPerson(person);
            return created;
        });
    }

    private RosterRow row(Person person, SprintReflectionEntity reflection) {
        StudentPart student = readStudent(reflection);
        return new RosterRow(person.getId(), person.getName(), person.getUid(), student.ranks().size(),
                reflection != null && reflection.getStudentData() != null,
                reflection != null && reflection.getTeacherData() != null,
                reflection == null ? null : reflection.getUpdatedAt());
    }

    private ReflectionView view(SprintRetroEntity sprint, Person person, SprintReflectionEntity reflection) {
        Person teacher = reflection == null ? null : reflection.getTeacher();
        return new ReflectionView(SprintView.of(sprint), person.getId(), person.getName(),
                readStudent(reflection), reflection == null ? null : reflection.getUpdatedAt(),
                readTeacher(reflection), reflection == null ? null : reflection.getTeacherUpdatedAt(),
                teacher == null ? null : teacher.getName());
    }

    private StudentPart readStudent(SprintReflectionEntity reflection) {
        if (reflection == null || reflection.getStudentData() == null) {
            return StudentPart.empty();
        }
        StudentPart part = read(reflection.getStudentData(), StudentPart.class);
        return new StudentPart(orEmpty(part.ranks()), orEmpty(part.text()));
    }

    private TeacherPart readTeacher(SprintReflectionEntity reflection) {
        if (reflection == null || reflection.getTeacherData() == null) {
            return TeacherPart.empty();
        }
        TeacherPart part = read(reflection.getTeacherData(), TeacherPart.class);
        return new TeacherPart(orEmpty(part.ranks()), orEmpty(part.comments()), part.overall());
    }

    private <T> T read(String json, Class<T> type) {
        try {
            return objectMapper.readValue(json, type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Stored sprint reflection is not valid JSON", e);
        }
    }

    private String write(Object part) {
        try {
            return objectMapper.writeValueAsString(part);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not store the sprint reflection", e);
        }
    }

    private static <K, V> Map<K, V> orEmpty(Map<K, V> map) {
        return map == null ? Map.of() : map;
    }

    private static String trim(String text) {
        return text == null || text.isBlank() ? null : text.strip();
    }
}
