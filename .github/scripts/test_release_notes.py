#!/usr/bin/env python3
"""Exercise the same release generator as CI against small, local Git histories."""
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

import release_notes

SCRIPT = Path(__file__).resolve().with_name("release_notes.py")


class ReleaseNotesTest(unittest.TestCase):
    def setUp(self):
        self.repo = tempfile.TemporaryDirectory()
        self.addCleanup(self.repo.cleanup)
        self.git("init", "-q")
        self.tree = self.git("write-tree")
        self.base = self.commit("Previously released")

    def git(self, *args):
        return subprocess.check_output(
            ["git", "-c", "user.name=Release test", "-c", "user.email=test@example.com", *args],
            cwd=self.repo.name, encoding="utf-8").strip()

    def commit(self, message, *parents):
        args = ["commit-tree", self.tree, "-m", message]
        for parent in parents:
            args.extend(["-p", parent])
        return self.git(*args)

    def generate(self, source, previous="v0.0.70"):
        env = dict(os.environ, PREVIOUS_TAG=previous, TAG_NAME="v0.0.71", SOURCE_SHA=source,
                   VERSION_CODE="72", NEW_VERSION_CODE="73", GITHUB_SERVER_URL="https://github.com",
                   GITHUB_REPOSITORY="owner/repo", PYTHONIOENCODING="utf-8")
        return subprocess.check_output([sys.executable, str(SCRIPT)], cwd=self.repo.name,
                                       env=env, encoding="utf-8")

    def test_one_title_per_pr_and_only_the_built_revision(self):
        self.git("tag", "-a", "v0.0.70", self.base, "-m", "Release")
        feature = self.commit("Internal implementation", self.base)
        fixup = self.commit("Address review", feature)
        merged = self.commit("[skip ci] Merge pull request #134 from dev/topic\n\n"
                             "Add automatic bike service fallback\n\nThis should fix #132", self.base, fixup)
        source = self.commit("Remember overlay position (#135)", merged)
        self.git("update-ref", "HEAD", self.commit("Later work", source))

        body = self.generate(source)
        self.assertTrue(body.startswith("## Grupetto Release v0.0.71\n"))
        self.assertIn("**Build Code:** 73 (was 72)", body)
        self.assertIn(f"**Commit:** {source}", body)
        self.assertIn("https://github.com/owner/repo/compare/v0.0.70...v0.0.71", body)
        self.assertIn("### Changes\n- Remember overlay position (#135)\n"
                      "- Add automatic bike service fallback (#134)\n\n### Installation\n", body)

    def test_titleless_merge_falls_back_to_new_commits_even_with_detached_release_tag(self):
        # A concurrent merge prevented the bot's version commit reaching develop.
        published = self.commit("Auto-update version to v0.0.70 (build 72)", self.base)
        self.git("tag", "v0.0.70", published)
        change = self.commit("Show cadence · RPM [no ci]", self.base)
        repeated = self.commit("Show cadence · RPM", change)
        merged = self.commit("Merge pull request #131 from user/branch", self.base, repeated)
        self.assertIn("### Changes\n- Show cadence · RPM\n\n### Installation", self.generate(merged))

    def test_version_only_build_has_no_bot_chatter(self):
        self.git("tag", "v0.0.70", self.base)
        source = self.commit("Auto-update version to v0.0.70 (build 72)", self.base)
        self.assertIn("### Changes\n- No new changes to list for this build.\n\n### Installation",
                      self.generate(source))

    def test_first_release_limits_the_about_screen_and_links_to_history(self):
        source = self.base
        for i in range(release_notes.MAX_CHANGES):
            source = self.commit(f"Feature {i} " + "x" * 300, source)
        body = self.generate(source, previous="v0.0.0")
        self.assertIn("https://github.com/owner/repo/commits/v0.0.71", body)
        bullets = [line for line in body.splitlines() if line.startswith("- ")]
        self.assertEqual(release_notes.MAX_CHANGES + 1, len(bullets))
        self.assertTrue(all(len(line) <= release_notes.MAX_LENGTH + 2 for line in bullets))
        self.assertIn("full changelog", bullets[-1])


if __name__ == "__main__":
    unittest.main(verbosity=2)
