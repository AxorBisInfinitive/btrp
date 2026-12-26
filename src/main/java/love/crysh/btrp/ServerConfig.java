package love.crysh.btrp;

record ServerConfig(int port, Action action) {
    enum Action { RUN, HELP, VERSION }

    static ServerConfig parse(String[] args) {
        if (args.length == 0) {
            return new ServerConfig(8080, Action.RUN);
        }
        if (args.length == 1 && args[0].equals("--help")) {
            return new ServerConfig(8080, Action.HELP);
        }
        if (args.length == 1 && args[0].equals("--version")) {
            return new ServerConfig(8080, Action.VERSION);
        }
        if (args.length == 2 && args[0].equals("--port")) {
            try {
                int port = Integer.parseInt(args[1]);
                if (port >= 1 && port <= 65535 && args[1].matches("[0-9]+")) {
                    return new ServerConfig(port, Action.RUN);
                }
            } catch (NumberFormatException ignored) {
                // Report all invalid ports consistently.
            }
            throw new IllegalArgumentException("Port must be an integer from 1 to 65535");
        }
        throw new IllegalArgumentException("Usage: btrp [--port PORT | --help | --version]");
    }
}
