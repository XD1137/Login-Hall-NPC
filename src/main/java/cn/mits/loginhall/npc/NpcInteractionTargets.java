package cn.mits.loginhall.npc;

final class NpcInteractionTargets {
    private NpcInteractionTargets() {
    }

    static boolean validTransferTarget(String value) {
        if (value == null || value.isBlank() || value.length() > 256
                || value.chars().anyMatch(Character::isWhitespace)) return false;
        int separator = value.lastIndexOf(':');
        if (separator <= 0 || separator == value.length() - 1) return false;
        String host = value.substring(0, separator);
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }
        if (host.isBlank() || host.contains("/") || host.contains("@")) return false;
        try {
            int port = Integer.parseInt(value.substring(separator + 1));
            return port >= 1 && port <= 65535;
        } catch (NumberFormatException error) {
            return false;
        }
    }
}
