package tutor.notificationservice;

enum Channel {
    EMAIL,
    TELEGRAM;

    static Channel fromPath(String path) {
        return switch (path) {
            case "email" -> EMAIL;
            case "telegram" -> TELEGRAM;
            default -> throw NotificationProblem.invalid();
        };
    }
}
