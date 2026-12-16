#!/usr/bin/env python3
"""Tests for sync_capstone_groups.py. Run:  python3 -m unittest scripts/test_sync_capstone_groups.py -v

FAKE TEST DATA: every project, permalink and group below is made up and starts with fake-test. Nothing reads the real
Pages repository.
"""
import contextlib
import importlib.util
import io
import json
import os
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
spec = importlib.util.spec_from_file_location("sync_capstone_groups", os.path.join(HERE, "sync_capstone_groups.py"))
sync = importlib.util.module_from_spec(spec)
spec.loader.exec_module(sync)


def post(permalink='"/capstone/fake-test-one/"', group='"fake-test-group"', extra="", capstone=True):
    lines = ["---", "title: Fake Test Project", f"permalink: {permalink}" if permalink is not None else "", extra]
    if capstone:
        lines += ["capstone_project:", "  course: CSP"]
        if group is not None:
            lines.append(f"  team_group: {group}")
    lines += ["---", "", "The page."]
    return "\n".join(line for line in lines if line != "")


class Pages:
    """A made-up checkout of the Pages repository, in a temporary folder."""

    def __init__(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.root = self._tmp.name
        self.posts = os.path.join(self.root, sync.POSTS)
        os.makedirs(self.posts)

    def add(self, name, text, folder=""):
        directory = os.path.join(self.posts, folder)
        os.makedirs(directory, exist_ok=True)
        with open(os.path.join(directory, name), "w", encoding="utf-8") as fh:
            fh.write(text)

    def out(self):
        return os.path.join(self.root, "capstone_groups.json")

    def read_out(self):
        with open(self.out(), encoding="utf-8") as fh:
            return fh.read()

    def close(self):
        self._tmp.cleanup()


def run(pages, *args):
    """(exit code, what it printed, what it printed as an error) for one run of the script."""
    out, err = io.StringIO(), io.StringIO()
    with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
        code = sync.main(["--pages", pages.root, "--out", pages.out(), *args])
    return code, out.getvalue(), err.getvalue()


class ReadingThePages(unittest.TestCase):
    def setUp(self):
        self.pages = Pages()
        self.addCleanup(self.pages.close)

    def test_a_project_with_a_group_is_listed_by_its_permalink(self):
        self.pages.add("a.md", post())
        self.assertEqual(sync.read_pairs(self.pages.root), {"/capstone/fake-test-one/": "fake-test-group"})

    def test_posts_in_year_folders_are_found_and_the_output_is_in_permalink_order(self):
        self.pages.add("b.md", post('"/capstone/fake-test-b/"', '"fake-test-b-group"'), "2026-2027")
        self.pages.add("a.md", post('"/capstone/fake-test-a/"', '"fake-test-a-group"'), "2025-2026")
        self.assertEqual(sync.render(sync.read_pairs(self.pages.root)),
                         '{\n  "/capstone/fake-test-a/": "fake-test-a-group",\n  "/capstone/fake-test-b/": "fake-test-b-group"\n}\n')

    def test_a_quoted_or_unquoted_permalink_and_a_group_with_spaces_around_it_are_read(self):
        self.pages.add("a.md", post("/capstone/fake-test-a/", '"  fake-test-a-group "'))
        self.assertEqual(sync.read_pairs(self.pages.root), {"/capstone/fake-test-a/": "fake-test-a-group"})

    def test_a_post_with_no_team_group_a_page_that_is_not_a_project_and_other_files_are_left_out(self):
        self.pages.add("no-group.md", post('"/capstone/fake-test-none/"', None))
        self.pages.add("not-a-project.md", post('"/fake-test/page/"', None, capstone=False))
        self.pages.add("plain.md", "No front matter at all.\n")
        self.pages.add("README.txt", post())
        self.assertEqual(sync.read_pairs(self.pages.root), {})

    def test_two_projects_may_share_one_group(self):
        self.pages.add("a.md", post('"/capstone/fake-test-a/"', '"fake-test-shared"'))
        self.pages.add("b.md", post('"/capstone/fake-test-b/"', '"fake-test-shared"'))
        self.assertEqual(set(sync.read_pairs(self.pages.root).values()), {"fake-test-shared"})

    def refused(self, text, words):
        self.pages.add("bad.md", text)
        with self.assertRaises(sync.SyncError) as caught:
            sync.read_pairs(self.pages.root)
        self.assertIn(words, str(caught.exception))
        self.assertIn("bad.md", str(caught.exception), "the message names the post")

    def test_a_group_with_no_permalink_is_refused(self):
        self.refused(post(None), "is not like /capstone/example/")

    def test_a_permalink_spring_can_not_choose_is_refused(self):
        for permalink in ('"/capstone/fake-test"', '"/capstone/Fake_Test/"', '"/capstone/fake/test/"', '"/fake-test/page/"', "5"):
            with self.subTest(permalink=permalink):
                self.pages = Pages()
                self.addCleanup(self.pages.close)
                self.refused(post(permalink), "is not like /capstone/example/")

    def test_a_group_that_is_not_a_name_is_refused(self):
        for group in ('""', "5", "[a, b]", "true"):
            with self.subTest(group=group):
                self.pages = Pages()
                self.addCleanup(self.pages.close)
                self.refused(post(group=group), "must be the name of the team's group")

    def test_a_class_group_is_refused_in_any_case(self):
        for group in ("CSP", "csa", "Csh", "CSSE"):
            with self.subTest(group=group):
                self.pages = Pages()
                self.addCleanup(self.pages.close)
                self.refused(post(group=f'"{group}"'), "the class group")

    def test_a_permalink_on_two_posts_is_refused_and_both_are_named(self):
        self.pages.add("first.md", post())
        self.pages.add("second.md", post())
        with self.assertRaises(sync.SyncError) as caught:
            sync.read_pairs(self.pages.root)
        self.assertIn("first.md", str(caught.exception))
        self.assertIn("second.md", str(caught.exception))

    def test_front_matter_that_is_not_yaml_is_refused(self):
        self.refused("---\ntitle: [unclosed\n---\nThe page.", "not valid YAML")

    def test_pages_that_are_not_a_checkout_are_refused(self):
        with self.assertRaises(sync.SyncError):
            sync.read_pairs(os.path.join(self.pages.root, "fake-test-nowhere"))


class RunningTheScript(unittest.TestCase):
    def setUp(self):
        self.pages = Pages()
        self.addCleanup(self.pages.close)
        self.pages.add("a.md", post('"/capstone/fake-test-a/"', '"fake-test-a-group"'))

    def test_it_writes_the_file_and_a_second_run_finds_it_up_to_date(self):
        code, out, _ = run(self.pages)
        self.assertEqual(code, 0)
        self.assertIn("wrote", out)
        self.assertEqual(json.loads(self.pages.read_out()), {"/capstone/fake-test-a/": "fake-test-a-group"})
        code, out, _ = run(self.pages)
        self.assertEqual((code, "up to date" in out), (0, True))

    def test_check_changes_nothing_and_names_every_project_to_add_remove_or_change(self):
        with open(self.pages.out(), "w", encoding="utf-8") as fh:
            fh.write('{\n  "/capstone/fake-test-a/": "fake-test-old-name",\n  "/capstone/fake-test-gone/": "fake-test-gone-group"\n}\n')
        self.pages.add("b.md", post('"/capstone/fake-test-b/"', '"fake-test-b-group"'))
        before = self.pages.read_out()
        code, out, _ = run(self.pages, "--check")
        self.assertEqual(code, 1)
        self.assertIn("add     /capstone/fake-test-b/ -> fake-test-b-group", out)
        self.assertIn("remove  /capstone/fake-test-gone/", out)
        self.assertIn("change  /capstone/fake-test-a/: fake-test-old-name -> fake-test-a-group", out)
        self.assertEqual(self.pages.read_out(), before, "--check never writes")

    def test_check_passes_when_the_file_is_true_and_fails_when_there_is_no_file(self):
        self.assertEqual(run(self.pages, "--check")[0], 1)
        self.assertFalse(os.path.exists(self.pages.out()))
        run(self.pages)
        self.assertEqual(run(self.pages, "--check")[0], 0)

    def test_a_file_with_the_same_projects_written_differently_is_out_of_date(self):
        with open(self.pages.out(), "w", encoding="utf-8") as fh:
            fh.write('{"/capstone/fake-test-a/":"fake-test-a-group"}')
        code, out, _ = run(self.pages, "--check")
        self.assertEqual(code, 1)
        self.assertIn("written differently", out)

    def test_a_rewrite_that_would_remove_more_than_half_the_projects_is_refused_unless_allowed(self):
        """A stale copy of the pages lacks the newest projects, so the file would lose them."""
        with open(self.pages.out(), "w", encoding="utf-8") as fh:
            fh.write('{\n  "/capstone/fake-test-a/": "fake-test-a-group",\n  "/capstone/fake-test-x/": "fake-test-x-group",\n'
                     '  "/capstone/fake-test-y/": "fake-test-y-group"\n}\n')
        before = self.pages.read_out()
        code, _, err = run(self.pages)
        self.assertEqual(code, 2)
        self.assertIn("would remove 2 of the 3 projects", err)
        self.assertIn("--allow-removals", err)
        self.assertEqual(self.pages.read_out(), before, "nothing is written")
        self.assertEqual(run(self.pages, "--check")[0], 1, "--check still reports the differences")
        self.assertEqual(run(self.pages, "--allow-removals")[0], 0)
        self.assertEqual(json.loads(self.pages.read_out()), {"/capstone/fake-test-a/": "fake-test-a-group"})

    def test_removing_a_project_or_a_minority_of_them_needs_no_flag(self):
        with open(self.pages.out(), "w", encoding="utf-8") as fh:
            fh.write('{\n  "/capstone/fake-test-a/": "fake-test-a-group",\n  "/capstone/fake-test-x/": "fake-test-x-group"\n}\n')
        code, out, _ = run(self.pages)  # 1 of 2 goes: exactly half, not more
        self.assertEqual(code, 0)
        self.assertIn("remove  /capstone/fake-test-x/", out)

    def test_a_file_that_can_not_be_read_at_all_is_reported_and_then_rewritten_not_a_crash(self):
        """For example a half-saved file."""
        with open(self.pages.out(), "w", encoding="utf-8") as fh:
            fh.write('{\n  "/capstone/fake-test-a/": ')
        code, out, err = run(self.pages, "--check")
        self.assertEqual((code, err), (1, ""))
        self.assertIn("not valid JSON", out)
        self.assertIn("add     /capstone/fake-test-a/ -> fake-test-a-group", out)
        code, out, _ = run(self.pages)
        self.assertEqual(code, 0)
        self.assertEqual(json.loads(self.pages.read_out()), {"/capstone/fake-test-a/": "fake-test-a-group"})

    def test_a_trailing_comma_is_read_past_so_only_the_real_differences_are_listed(self):
        """A project line deleted by hand, with the comma above it left behind."""
        with open(self.pages.out(), "w", encoding="utf-8") as fh:
            fh.write('{\n  "/capstone/fake-test-b/": "fake-test-b-group",\n  \n}\n')
        self.pages.add("b.md", post('"/capstone/fake-test-b/"', '"fake-test-b-group"'))
        code, out, _ = run(self.pages, "--check")
        self.assertEqual(code, 1)
        self.assertIn("not valid JSON", out)
        self.assertIn("Spring would not start", out)
        self.assertIn("add     /capstone/fake-test-a/ -> fake-test-a-group", out)
        self.assertNotIn("fake-test-b-group", out, "the project that is in the file is not listed")
        code, _, _ = run(self.pages)
        self.assertEqual(code, 0)
        self.assertEqual(json.loads(self.pages.read_out()), {"/capstone/fake-test-a/": "fake-test-a-group", "/capstone/fake-test-b/": "fake-test-b-group"})

    def test_a_file_that_is_not_an_object_is_treated_the_same_way(self):
        with open(self.pages.out(), "w", encoding="utf-8") as fh:
            fh.write("[1, 2]\n")
        code, out, _ = run(self.pages, "--check")
        self.assertEqual(code, 1)
        self.assertIn("not one object", out)

    def test_an_error_writes_nothing_and_exits_with_2(self):
        with open(self.pages.out(), "w", encoding="utf-8") as fh:
            fh.write("{}\n")
        self.pages.add("bad.md", post('"/capstone/fake-test-bad/"', '"CSP"'))
        code, _, err = run(self.pages)
        self.assertEqual(code, 2)
        self.assertIn("not written", err)
        self.assertEqual(self.pages.read_out(), "{}\n")


if __name__ == "__main__":
    unittest.main()
