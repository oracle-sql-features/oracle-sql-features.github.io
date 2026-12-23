//JAVA 11+

import java.io.File;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.FileVisitor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;

import static java.lang.System.lineSeparator;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.FileVisitResult.CONTINUE;
import static java.util.Locale.ENGLISH;
import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.toList;

public class generate_navigation {
    public static void main(String... args) throws Exception {
        if (null == args || args.length != 1) {
            System.err.println("❌ Usage: java generate_navigation.java [DIRECTORY]");
            System.exit(1);
        }

        var pwd = Paths.get(args[0]);
        var featuresPath = Paths.get(pwd + "/features/");
        var categoriesPath = Paths.get(pwd + "/docs/modules/categories").normalize().toAbsolutePath();
        var versionsPath = Paths.get(pwd + "/docs/modules/versions").normalize().toAbsolutePath();
        var partialsPath = Paths.get(pwd + "/docs/modules/features/partials").normalize().toAbsolutePath();

        var categoriesMap = new TreeMap<String, Set<Feature>>();
        var versionsMap = new LinkedHashMap<String, Set<Feature>>();

        SourceFinder sourceFinder = new SourceFinder();
        Files.walkFileTree(featuresPath, sourceFinder);

        if (!sourceFinder.success) {
            System.err.println("❌ Unexpected error occurred while searching for feature files");
            System.exit(1);
        }

        if (!sourceFinder.duplicates.isEmpty()) {
            System.err.println("❌ Found duplicate feature files. Filenames must be unique. Rename and retry");
            sourceFinder.duplicates.forEach(System.err::println);
            System.exit(1);
        }

        var releasesByVersion = new LinkedHashMap<String, Release>();
        for (Release release : sourceFinder.releases) {
            versionsMap.put(release.getId(), new TreeSet<>());
            for (String version : release.versions) {
                var previous = releasesByVersion.putIfAbsent(version, release);
                if (previous != null) {
                    throw new IllegalStateException("Version " + version + " belongs to both "
                        + previous.getPath() + " and " + release.getPath());
                }
            }
        }

        var features = new LinkedHashSet<Feature>();
        for (Map.Entry<String, Path> e : sourceFinder.features.entrySet()) {
            var page = e.getKey();
            var f = e.getValue();

            System.out.printf("➡️  Processing %s%n", page);
            var version = extractAttribute(f, ":database-version:");
            var release = releasesByVersion.get(version);
            if (release == null) {
                throw new IllegalStateException("No release defined for version " + version + " in " + f);
            }
            var categories = extractAttribute(f, ":database-category:").split(" ");
            var feature = new Feature(f, version, release, categories);
            features.add(feature);

            for (String category : categories) {
                categoriesMap.computeIfAbsent(category.toLowerCase(ENGLISH), c -> new TreeSet<>()).add(feature);
            }

            versionsMap.get(release.getId()).add(feature);
        }

        System.out.printf("🛠  Generating categories%n");
        copyPartials(sourceFinder.categories.values(), "Categories", categoriesPath);
        System.out.printf("🛠  Generating versions%n");
        copyPartials(sourceFinder.releases, "Versions", versionsPath);

        generateIncludes(categoriesPath, sourceFinder.categories.values(), sourceFinder.releases, "categories", "versions");
        generateIncludes(versionsPath, sourceFinder.releases, sourceFinder.categories.values(), "versions", "categories");

        System.out.printf("🛠  Generating pages%n");
        generateNavigation(categoriesPath, categoriesMap, true);
        generateNavigation(versionsPath, versionsMap, false);
        copyFeatures(features, partialsPath);
    }

    private static void generateIncludes(Path path, Collection<? extends Item> outer, Collection<? extends Item> inner,
                                         String outerLabel, String innerLabel) throws IOException {
        var pages = path.resolve("pages");

        for (Item o : outer) {
            var outerId = o.getId().toLowerCase(ENGLISH);
            writeInclude(pages.resolve(outerId).resolve("index.adoc"),
                outerLabel + ":partial$" + outerId + ".adoc", releaseAliases(o, "", "/index.adoc"));

            for (Item i : inner) {
                var innerId = i.getId().toLowerCase(ENGLISH);
                var aliases = o instanceof Release
                    ? releaseAliases(o, "", "/" + innerId + "/index.adoc")
                    : releaseAliases(i, outerId + "/", "/index.adoc");
                writeInclude(pages.resolve(outerId).resolve(innerId).resolve("index.adoc"),
                    innerLabel + ":partial$" + innerId + ".adoc", aliases);
            }
        }
    }

    private static List<String> releaseAliases(Item item, String prefix, String suffix) {
        if (item instanceof Release) {
            return ((Release) item).versions.stream().map(version -> prefix + version + suffix).collect(toList());
        }
        return List.of();
    }

    private static void writeInclude(Path page, String target, List<String> aliases) throws IOException {
        var header = aliases.isEmpty() ? "" : ":page-aliases: " + String.join(", ", aliases) + lineSeparator();
        Files.createDirectories(page.getParent());
        Files.writeString(page, header + "include::" + target + "[]" + lineSeparator());
    }

    private static void generateNavigation(Path path, Map<String, Set<Feature>> data, boolean byCategory) throws IOException {
        StringBuilder indexNav = new StringBuilder("* xref:index.adoc[]");
        indexNav.append(lineSeparator());

        for (Map.Entry<String, Set<Feature>> e : data.entrySet()) {
            var classifier = e.getKey();
            var normalizedClassifier = classifier.toLowerCase(ENGLISH);
            var features = e.getValue();

            System.out.printf("🔖 Generating %s%n", normalizedClassifier);
            var index = path.resolve("pages/" + normalizedClassifier + "/index.adoc");
            // create page if it does not exist
            if (!Files.exists(index)) {
                Files.createDirectories(index.getParent());
                Files.write(index, ("= " + classifier + lineSeparator()).getBytes(UTF_8));
            }

            indexNav.append("** xref:")
                .append(normalizedClassifier)
                .append("/index.adoc[]")
                .append(lineSeparator());

            System.out.printf("🔖 Generating %s/features%n", normalizedClassifier);

            indexNav.append("*** All")
                .append(lineSeparator());

            for (Feature feature : features) {
                var featureFilename = feature.path.getFileName().toString();

                indexNav.append("**** xref:")
                    .append(normalizedClassifier)
                    .append("/features/")
                    .append(featureFilename)
                    .append("[]")
                    .append(lineSeparator());

                // create partial
                System.out.printf("📝 Generating %s/features/%s%n", normalizedClassifier, featureFilename);
                var partial = path.resolve("pages/" + normalizedClassifier + "/features/" + featureFilename);
                var aliases = byCategory ? List.<String>of() : List.of(feature.version + "/features/" + featureFilename);
                writeInclude(partial, "features:partial$" + featureFilename, aliases);
            }

            if (byCategory) {
                Map<Release, List<Feature>> releasedFeatures = features.stream()
                    .collect(groupingBy(feature -> feature.release, TreeMap::new, toList()));

                for (Map.Entry<Release, List<Feature>> ve : releasedFeatures.entrySet()) {
                    String release = ve.getKey().getId();

                    System.out.printf("🔖 Generating %s/%s%n", normalizedClassifier, release);

                    indexNav.append("*** xref:")
                        .append(normalizedClassifier)
                        .append("/")
                        .append(release)
                        .append("/index.adoc[]")
                        .append(lineSeparator());

                    for (Feature feature : ve.getValue()) {
                        var featureFilename = feature.path.getFileName().toString();

                        indexNav.append("**** xref:").
                            append(normalizedClassifier)
                            .append("/")
                            .append(release)
                            .append("/")
                            .append(featureFilename)
                            .append("[]")
                            .append(lineSeparator());

                        // create partial
                        System.out.printf("📝 Generating %s/%s/%s%n", normalizedClassifier, release, featureFilename);
                        var partial = path.resolve("pages/" + normalizedClassifier + "/" + release + "/" + featureFilename);
                        writeInclude(partial, "features:partial$" + featureFilename,
                            List.of(normalizedClassifier + "/" + feature.version + "/" + featureFilename));
                    }
                }
            } else {
                var categorized = new TreeMap<String, Set<Feature>>();
                for (Feature feature : features) {
                    for (String category : feature.categories) {
                        categorized.computeIfAbsent(category.toLowerCase(ENGLISH), k -> new TreeSet<>())
                            .add(feature);
                    }
                }

                for (Map.Entry<String, Set<Feature>> k : categorized.entrySet()) {
                    var category = k.getKey().toLowerCase(ENGLISH);

                    System.out.printf("🔖 Generating %s/%s%n", classifier, category);

                    indexNav.append("*** xref:")
                        .append(classifier)
                        .append("/")
                        .append(category)
                        .append("/index.adoc[]")
                        .append(lineSeparator());

                    for (Feature feature : k.getValue()) {
                        var featureFilename = feature.path.getFileName().toString();

                        indexNav.append("**** xref:").
                            append(classifier)
                            .append("/")
                            .append(category)
                            .append("/")
                            .append(featureFilename)
                            .append("[]")
                            .append(lineSeparator());

                        // create partial
                        System.out.printf("📝 Generating %s/%s/%s%n", classifier, category, featureFilename);
                        var partial = path.resolve("pages/" + classifier + "/" + category + "/" + featureFilename);
                        writeInclude(partial, "features:partial$" + featureFilename,
                            List.of(feature.version + "/" + category + "/" + featureFilename));
                    }
                }
            }
        }
        Files.write(path.resolve("nav.adoc"), indexNav.toString().getBytes(UTF_8));
    }

    private static int compareVersions(String left, String right) {
        var leftParts = left.split("\\.");
        var rightParts = right.split("\\.");
        for (int i = 0; i < Math.min(leftParts.length, rightParts.length); i++) {
            int order = Integer.compare(Integer.parseInt(leftParts[i]), Integer.parseInt(rightParts[i]));
            if (order != 0) {
                return order;
            }
        }

        int order = Integer.compare(leftParts.length, rightParts.length);
        return order == 0 ? left.compareTo(right) : order;
    }

    private static void copyFeatures(Set<Feature> features, Path partials) throws IOException {
        deleteFiles(partials);
        Files.createDirectories(partials);

        for (Feature feature : features) {
            var content = new String(Files.readAllBytes(feature.path));
            content = content.replace("[[feature_summary]]", feature.asSummary());
            Files.write(partials.resolve(feature.path.getFileName()), content.getBytes(UTF_8));
        }
    }

    private static <I extends Item> void copyPartials(Collection<I> items, String title, Path path) throws IOException {
        var partials = path.resolve("partials");
        var pages = path.resolve("pages");

        deleteFiles(path);
        Files.createDirectories(partials);
        Files.createDirectories(pages);

        for (I item : items) {
            var content = new String(Files.readAllBytes(item.getPath()));
            Files.write(partials.resolve(item.getPath().getFileName()), content.getBytes(UTF_8));
        }

        var index = pages.resolve("index.adoc");
        var content = new StringBuilder("= ")
            .append(title)
            .append(lineSeparator())
            .append(lineSeparator());
        for (Item item : items) {
            content.append("* xref:")
                .append(item.getId().toLowerCase(ENGLISH))
                .append("/index.adoc[]")
                .append(lineSeparator());
        }
        Files.write(index, content.toString().getBytes(UTF_8));
    }

    private static String extractAttribute(Path file, String attributeName) throws IOException {
        Optional<String> line;
        try (Stream<String> lines = Files.lines(file)) {
            line = lines.filter(s -> s.startsWith(attributeName)).findFirst();
        }

        if (line.isEmpty()) {
            System.err.printf("❌ Missing %s in %s%n", attributeName, file.toAbsolutePath());
            System.exit(1);
        }

        return line.get().substring(attributeName.length()).trim();
    }

    private static String extractTitle(Path file) {
        try (Stream<String> stream = Files.lines(file)) {
            Optional<String> line = stream.map(String::trim)
                .filter(s -> s.startsWith("= "))
                .findFirst();
            if (line.isEmpty()) {
                System.err.printf("❌ Missing title in %s%n", file.toAbsolutePath());
                System.exit(1);
            }

            return line.get().substring(2).trim();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void deleteFiles(Path path) throws IOException {
        if (Files.exists(path)) {
            try (Stream<Path> stream = Files.walk(path)) {
                stream
                    .sorted(Comparator.reverseOrder())
                    .map(Path::toFile)
                    .forEach(File::delete);
            }
            Files.deleteIfExists(path);
        }
    }

    private static class SourceFinder implements FileVisitor<Path> {
        private final Map<String, Category> categories = new TreeMap<>();
        private final Set<Release> releases = new TreeSet<>();
        private final Map<String, Path> features = new LinkedHashMap<>();
        private final Set<Path> duplicates = new LinkedHashSet<>();
        private boolean success = true;

        @Override
        public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
            return CONTINUE;
        }

        @Override
        public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
            String filename = file.getFileName().toString();
            if (filename.endsWith(".adoc")) {
                if (file.getParent().getFileName().toString().equals("_categories")) {
                    String id = filename.substring(0, filename.length() - 5);
                    Category category = new Category(file, id);
                    categories.put(category.getTitle(), category);
                } else if (file.getParent().getFileName().toString().equals("_versions")) {
                    String id = filename.substring(0, filename.length() - 5);
                    var versions = List.of(extractAttribute(file, ":database-versions:").split("\\s+"));
                    releases.add(new Release(file, id, versions));
                } else if (!features.containsKey(filename)) {
                    features.put(filename, file);
                } else {
                    duplicates.add(file);
                }
            }
            return CONTINUE;
        }

        @Override
        public FileVisitResult postVisitDirectory(Path dir, IOException exc) {
            return CONTINUE;
        }

        @Override
        public FileVisitResult visitFileFailed(Path file, IOException e) {
            success = false;
            return CONTINUE;
        }
    }

    public interface Item {
        String getId();

        String getTitle();

        Path getPath();
    }

    private static class Feature implements Comparable<Feature>, Item {
        private final Path path;
        private final String id;
        private final String version;
        private final Release release;
        private final String[] categories;
        private final String title;

        private Feature(Path path, String version, Release release, String[] categories) {
            this.path = path;
            this.version = version;
            this.release = release;
            this.categories = categories;
            this.title = extractTitle(path);
            var id = path.getFileName().toString();
            this.id = id.substring(0, id.length() - 5);
        }


        @Override
        public String getId() {
            return id;
        }

        @Override
        public String getTitle() {
            return title;
        }

        @Override
        public Path getPath() {
            return path;
        }

        private String asSummary() {
            StringBuilder b = new StringBuilder("[horizontal]");
            b.append(lineSeparator());

            b.append("Version:: ")
                .append("xref:versions:")
                .append(release.getId())
                .append("/index.adoc[] (")
                .append(version)
                .append(")")
                .append(lineSeparator());

            b.append("Categories:: ");
            for (int i = 0; i < categories.length; i++) {
                var category = categories[i];
                if (i > 0) b.append(", ");
                b.append("xref:categories:")
                    .append(category.toLowerCase(ENGLISH))
                    .append("/index.adoc[]");
            }
            b.append(lineSeparator());

            return b.toString();
        }

        @Override
        public int compareTo(Feature o) {
            int order = title.compareTo(o.title);
            return order == 0 ? id.compareTo(o.id) : order;
        }
    }

    private static class Category implements Comparable<Category>, Item {
        private final Path path;
        private final String id;
        private final String title;

        private Category(Path path, String id) {
            this.path = path;
            this.id = id;
            this.title = extractTitle(path);
        }

        @Override
        public Path getPath() {
            return path;
        }

        @Override
        public String getId() {
            return id;
        }

        @Override
        public String getTitle() {
            return title;
        }

        @Override
        public int compareTo(Category o) {
            return title.compareTo(o.title);
        }
    }

    private static class Release implements Comparable<Release>, Item {
        private final Path path;
        private final String id;
        private final List<String> versions;
        private final String title;

        private Release(Path path, String id, List<String> versions) {
            this.path = path;
            this.id = id;
            this.versions = versions;
            this.title = extractTitle(path);
        }

        @Override
        public String getId() {
            return id;
        }

        @Override
        public Path getPath() {
            return path;
        }

        @Override
        public String getTitle() {
            return title;
        }

        @Override
        public int compareTo(Release o) {
            int order = compareVersions(versions.get(0), o.versions.get(0));
            return order == 0 ? id.compareTo(o.id) : order;
        }
    }
}
