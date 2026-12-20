#!/usr/bin/env python3
"""Build the GitHub release body consumed by Grupetto's About screen."""
import os
import re
import subprocess

MAX_CHANGES = 12
MAX_LENGTH = 180
CI_MARKER = re.compile(r"\[(?:skip ci|ci skip|no ci|skip actions|actions skip)\]", re.I)
VERSION_BUMP = re.compile(r"Auto-update version to v\d+\.\d+\.\d+ \(build \d+\)")


def git_log(*args):
    output = subprocess.check_output(["git", "log", "-z", *args, "--"], encoding="utf-8", errors="replace")
    return output.split("\0")[:-1]


def clean(subject):
    return " ".join(CI_MARKER.sub("", subject).split())


def summaries(previous_tag, source_sha):
    # The previous tag can be on a bot commit outside the branch's ancestry.
    # Exclude everything reachable from it, even when following only first parents.
    exclude = [] if previous_tag == "v0.0.0" else ["^" + previous_tag]
    for record in git_log("--first-parent", "--format=%H %P%n%s%n%b", source_sha, *exclude):
        revisions, subject, body = record.split("\n", 2)
        commit, *parents = revisions.split()
        subject = clean(subject)
        if len(parents) < 2:
            yield subject
            continue

        # GitHub normally puts the PR title on the first line after the merge
        # subject. Leave out branch names, discussion and individual fixups.
        pr = re.match(r"Merge pull request (#\d+) from ", subject)
        if pr and body.strip():
            title = clean(body.strip().splitlines()[0])
            if title:
                yield f"{title} ({pr[1]})"
                continue

        # Some merges have no title. Include just the commits they introduced.
        for message in git_log("--no-merges", "--format=%s", commit, "^" + parents[0], *exclude):
            yield clean(message)


def changes(previous_tag, source_sha):
    bullets = []
    seen = set()
    for summary in summaries(previous_tag, source_sha):
        if not summary or VERSION_BUMP.fullmatch(summary) or summary.casefold() in seen:
            continue
        if len(bullets) == MAX_CHANGES:
            bullets.append("- See the full changelog on GitHub for more changes.")
            break
        seen.add(summary.casefold())
        if len(summary) > MAX_LENGTH:
            summary = summary[:MAX_LENGTH - 1].rstrip() + "…"
        bullets.append("- " + summary)
    return "\n".join(bullets) or "- No new changes to list for this build."


def release_body(tag, previous_tag, source_sha, version_code, new_version_code, repo_url):
    history = f"commits/{tag}" if previous_tag == "v0.0.0" else f"compare/{previous_tag}...{tag}"
    # The app displays only the lines between these exact section headings.
    return f"""## Grupetto Release {tag}

**Version:** {tag}
**Previous Version:** {previous_tag}
**Build Code:** {new_version_code} (was {version_code})
**Commit:** {source_sha}

[Full changelog]({repo_url}/{history})

### Changes
{changes(previous_tag, source_sha)}

### Installation
Download the APK file below and install on your Android device.

**Note:** You may need to enable "Install from unknown sources" in your device settings."""


if __name__ == "__main__":
    print(release_body(os.environ["TAG_NAME"], os.environ["PREVIOUS_TAG"], os.environ["SOURCE_SHA"],
                       os.environ["VERSION_CODE"], os.environ["NEW_VERSION_CODE"],
                       f"{os.environ['GITHUB_SERVER_URL']}/{os.environ['GITHUB_REPOSITORY']}"))
