package dev.utsvpn.android;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Local suggestions for echoed shell prompts only. No input capture, command history or network requests. */
final class Suggestions {
    private static final Pattern PROMPT = Pattern.compile(
            "(?:^|.*[\\$#%❯➜>λ])\\s*([a-z][a-z0-9-]*(?: [a-z0-9_-]*)?)$");
    private static final List<String> COMMANDS = List.of(
            "ls", "ls -la", "cd", "cat", "clear", "conda", "conda activate", "conda env",
            "pwd", "python", "python3", "pip", "pip list", "pip install", "node", "npm",
            "nvidia-smi", "nvtop", "htop", "top", "tmux", "tmux ls", "tmux attach", "tail",
            "less", "head", "git", "git status", "git log", "git diff", "git branch", "git pull",
            "grep", "find", "du", "du -sh", "df -h", "date", "whoami", "watch", "vim", "nano",
            "squeue", "sinfo", "sacct", "sbatch", "srun", "jupyter", "jupyter lab", "jupyter notebook");

    record Match(String label, String suffix) {}

    static List<Match> forLine(String beforeCursor) {
        Matcher prompt = PROMPT.matcher(beforeCursor);
        if (!prompt.matches()) return List.of();
        String typed = prompt.group(1);
        List<Match> result = new ArrayList<>(4);
        for (String item : COMMANDS) {
            if (item.startsWith(typed) && !item.equals(typed)) {
                result.add(new Match(item, item.substring(typed.length()) + " "));
                if (result.size() == 4) break;
            }
        }
        return result;
    }
}
