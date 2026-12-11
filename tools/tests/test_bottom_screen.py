import os
from pathlib import Path
import runpy
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

BIN = Path(__file__).resolve().parents[1] / "linuxfs/overlay/usr/local/bin"
MODULE = runpy.run_path(str(BIN / "droiddeck-game-env"))
bottom_screen = MODULE["bottom_screen"]
bottom_desktop = MODULE["bottom_desktop"]
running_games = MODULE["running_games"]
keep_top_game_in_front = MODULE["keep_top_game_in_front"]
follow_pad = MODULE["follow_pad"]
PAD = runpy.run_path(str(BIN / "droiddeck-pad-follow"))
decide = PAD["decide"]
touch_mode = PAD["touch_mode"]
TopMode = PAD["TopMode"]

# Seen on the AYN Thor (2026-12-09): the bottom desktop's KWin and the top game's reaper.
KWIN = ["kwin_wayland", "--xwayland", "--xwayland-display", ":2",
        "--xwayland-xauthority", "/run/droiddeck/xauth_AbCdEf", "--socket", "wayland-0"]
TOP_GAME = ["/root/.local/share/Steam/steamrtarm64/reaper", "SteamLaunch", "AppId=3483740", "--",
            "/root/.local/share/Steam/compatibilitytools.d/DroidDeck-Proton 11-14.5/droiddeck-proton-wrap",
            "waitforexitandrun", "/root/.local/share/Steam/steamapps/common/Cast n Chill/Cast n Chill.exe"]
AUDIO = ["/root/.local/share/Steam/linuxarm64/pw-audio-namespace", "--"] + TOP_GAME
OWN = ["/root/.local/share/Steam/steamrtarm64/reaper", "SteamLaunch", "AppId=3548580", "--",
       "/root/.local/share/Steam/compatibilitytools.d/DroidDeck-Proton 11-14.5/droiddeck-proton-wrap",
       "waitforexitandrun", "AppId=1"]


class BottomScreenTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        root = Path(self.tmp.name)
        self.proc = root / "proc"
        self.runtime = root / "wayland-rt-bottom"
        self.state = root / "state"
        self.proc.mkdir()
        self.runtime.mkdir()
        self.pid = 100
        self.front = []
        self.pads = []

    def tearDown(self):
        self.tmp.cleanup()

    def process(self, comm, args):
        self.pid += 1
        path = self.proc / str(self.pid)
        path.mkdir()
        (path / "comm").write_bytes(comm.encode() + b"\n")
        (path / "cmdline").write_bytes(b"\0".join(arg.encode() for arg in args) + b"\0")

    def desktop(self):
        self.process("kwin_wayland", KWIN)
        (self.runtime / "xauth_AbCdEf").write_bytes(b"cookie")

    def run_check(self, env=None, app_id="3548580"):
        return bottom_screen(dict(env or {}), app_id, proc=str(self.proc),
                             runtime_dirs=(str(self.runtime),), state_dir=str(self.state),
                             front=lambda env, bottom, top: self.front.append((bottom, top)),
                             pad=lambda env, app_id, display, xauth: self.pads.append((app_id, display, xauth)))

    def test_finds_the_bottom_desktop_and_its_xauth_file(self):
        self.desktop()
        self.process("bash", ["bash", "-c", "--xwayland-display :9"])
        self.assertEqual((":2", str(self.runtime / "xauth_AbCdEf")), bottom_desktop(str(self.proc), (str(self.runtime),)))

    def test_the_top_desktops_kwin_is_not_the_bottom_one(self):
        # A KDE session on the top screen: its xauth file is in the top's runtime directory, not here.
        self.process("kwin_wayland", KWIN)
        self.assertIsNone(bottom_desktop(str(self.proc), (str(self.runtime),)))

    def test_running_games_reads_the_reaper_app_ids_before_the_command(self):
        self.process("reaper", TOP_GAME)
        self.process("pw-audio-namesp", AUDIO)
        self.process("reaper", OWN)
        self.assertEqual({"3483740", "3548580"}, running_games(str(self.proc)))

    def test_a_game_started_beside_a_top_game_opens_on_the_bottom_desktop(self):
        self.desktop()
        self.process("reaper", TOP_GAME)
        self.process("reaper", OWN)
        env, note = self.run_check({"DISPLAY": ":0", "MESA_VK_WSI_DEBUG": "nodri3", "ENABLE_GAMESCOPE_WSI": "1"})
        self.assertEqual(":2", env["DISPLAY"])
        self.assertEqual(str(self.runtime / "xauth_AbCdEf"), env["XAUTHORITY"])
        self.assertEqual("0", env["ENABLE_GAMESCOPE_WSI"])
        self.assertEqual("nodri3,sw", env["MESA_VK_WSI_DEBUG"])
        # FIFO's present_wait stalls there: vsync off, and the bottom screen's cap instead.
        self.assertEqual("dxgi.syncInterval = 0", env["DXVK_CONFIG"])
        self.assertEqual("30", env["DXVK_FRAME_RATE"])
        self.assertEqual("30", env["VKD3D_FRAME_RATE"])
        self.assertIn("bottom screen", note)
        self.assertTrue((self.state / "3548580").is_file())
        self.assertEqual([("3548580", "3483740")], self.front)   # Steam's main game goes back to the top one
        self.assertEqual([("3548580", ":2", str(self.runtime / "xauth_AbCdEf"))], self.pads)

    def test_the_first_game_stays_on_the_top_screen(self):
        self.desktop()
        self.process("reaper", OWN)
        env = {"DISPLAY": ":0"}
        self.assertEqual((env, None), self.run_check(env))
        self.assertEqual([], self.pads)

    def test_a_game_left_on_the_bottom_does_not_hold_the_top(self):
        self.desktop()
        self.process("reaper", TOP_GAME)
        self.state.mkdir()
        (self.state / "3483740").write_text("1")
        (self.state / "3548580").write_text("1")
        env = {"DISPLAY": ":0"}
        self.assertEqual((env, None), self.run_check(env))
        self.assertFalse((self.state / "3548580").exists())   # this run is on the top screen

    def test_a_game_a_wrapper_sent_to_the_bottom_is_remembered_there(self):
        # local/linux/ubuntu/wrappers/droiddeck-bottom in the launch options, as the first game.
        self.desktop()
        env = {"DISPLAY": ":2", "XAUTHORITY": str(self.runtime / "xauth_AbCdEf")}
        result, note = self.run_check(env)
        self.assertEqual(env, result)
        self.assertIn("launch options", note)
        self.assertTrue((self.state / "3548580").is_file())
        self.assertEqual([], self.front)   # no game on the top screen yet
        self.assertEqual([("3548580", ":2", str(self.runtime / "xauth_AbCdEf"))], self.pads)
        # The next game finds the top screen free.
        self.process("reaper", OWN)
        top = {"DISPLAY": ":0"}
        self.assertEqual((top, None), self.run_check(top, app_id="3483740"))

    def test_without_a_bottom_desktop_the_game_stays_on_top_and_says_why(self):
        self.process("reaper", TOP_GAME)
        env = {"DISPLAY": ":0"}
        result, note = self.run_check(env)
        self.assertEqual(env, result)
        self.assertIn("no bottom desktop", note)

    def test_launch_options_pick_the_screen_and_the_bottom_frame_rate(self):
        self.desktop()
        env, _ = self.run_check({"DD_SCREEN": "bottom", "DD_BOTTOM_FPS": "15"})
        self.assertEqual(":2", env["DISPLAY"])
        self.assertEqual("15", env["DXVK_FRAME_RATE"])
        self.assertEqual("15", env["VKD3D_FRAME_RATE"])
        self.process("reaper", TOP_GAME)
        env = {"DD_SCREEN": "top", "DD_BOTTOM_FPS": "15", "DISPLAY": ":0"}
        self.assertEqual((env, None), self.run_check(env))

    def test_keep_top_starts_a_detached_helper_with_the_two_games(self):
        with mock.patch.object(subprocess, "Popen") as popen:
            keep_top_game_in_front({"DD_LAUNCH_DIR": "/run/droiddeck/launch"}, "3548580", "3483740")
            keep_top_game_in_front({}, "3548580", "3483740")   # no session: nothing to ask
        self.assertEqual(1, popen.call_count)
        args, kwargs = popen.call_args
        self.assertTrue(kwargs["start_new_session"])
        command = args[0]
        self.assertTrue(command[3].endswith("droiddeck-agent"))
        self.assertEqual("/run/droiddeck/launch", command[4])
        self.assertIn("main !== '3548580'", command[5])
        self.assertIn("SetRunningApp(3483740)", command[5])

    def test_keep_top_helper_asks_steam_until_the_time_is_up(self):
        agent = Path(self.tmp.name) / "agent.py"
        agent.write_text("def cdp_eval(agent_dir, js, timeout):\n"
                         "    assert str(agent_dir) == '/launch/agent', agent_dir\n"
                         "    return {'value': 'moved'}\n")
        result = subprocess.run([sys.executable, "-c", MODULE["KEEP_TOP_HELPER"], str(agent), "/launch", "js", "2.5", "3483740"],
                                capture_output=True, text=True, timeout=30)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual("droiddeck-game-env: Steam's main game back to 3483740 (the top screen)\n", result.stderr)

    def test_a_bad_frame_rate_is_ignored(self):
        self.desktop()
        self.process("reaper", TOP_GAME)
        for value in ("0", "abc", "-5", "99999"):
            env, _ = self.run_check({"DD_BOTTOM_FPS": value})
            self.assertEqual(":2", env["DISPLAY"])
            self.assertEqual("30", env["DXVK_FRAME_RATE"])

    def test_the_games_own_dxvk_config_is_kept(self):
        self.desktop()
        self.process("reaper", TOP_GAME)
        env, _ = self.run_check({"DXVK_CONFIG": "dxvk.tilerMode = False;"})
        self.assertEqual("dxvk.tilerMode = False; dxgi.syncInterval = 0", env["DXVK_CONFIG"])
        own = "dxgi.syncInterval = 1; dxvk.tilerMode = False"
        env, note = self.run_check({"DXVK_CONFIG": own})
        self.assertEqual(own, env["DXVK_CONFIG"])
        self.assertNotIn("vsync off", note)

    def test_the_steam_desktop_client_is_left_alone(self):
        # Steam in a desktop session opens its games on that desktop already.
        self.desktop()
        self.process("reaper", TOP_GAME)
        env = {"DD_DESKTOP": "1", "DISPLAY": ":1"}
        self.assertEqual((env, None), self.run_check(env))

    def test_no_app_id_is_left_alone(self):
        self.desktop()
        self.process("reaper", TOP_GAME)
        self.assertEqual(({}, None), self.run_check({}, app_id=None))

    def test_follow_pad_watches_the_top_displays_for_this_game(self):
        helper = BIN / "droiddeck-pad-follow"
        env = {"DISPLAY": ":0", "STEAM_GAME_DISPLAY_0": ":1", "XAUTHORITY": "/top/xauth"}
        with mock.patch.object(subprocess, "Popen") as popen:
            follow_pad(env, "3548580", ":2", "/x/xauth_AbCdEf")
            follow_pad(env, "not-an-app", ":2", "/x/xauth_AbCdEf")
        self.assertEqual(1, popen.call_count)
        args, kwargs = popen.call_args
        self.assertEqual([str(helper), "3548580", str(os.getpid()), ":2", "/x/xauth_AbCdEf", ":0", ":1"], args[0][1:])
        self.assertIs(env, kwargs["env"])
        self.assertTrue(kwargs["start_new_session"])
        # A game a launch option wrapper sent to the bottom has DISPLAY=:2 already.
        with mock.patch.object(subprocess, "Popen") as popen:
            follow_pad(dict(env, DISPLAY=":2"), "3548580", ":2", "/x/xauth_AbCdEf")
        self.assertEqual([":1", ":0"], popen.call_args[0][0][6:])


class PadFollowTest(unittest.TestCase):
    BOTTOM, TOP = 3483740, 3548580

    def test_the_bottom_game_takes_the_controller_at_start_and_on_a_bottom_touch(self):
        self.assertEqual(self.BOTTOM, decide("bottom", self.BOTTOM, self.TOP, self.TOP))
        self.assertEqual(self.BOTTOM, decide("bottom", self.BOTTOM, 769, 769))   # over Steam's menu too
        self.assertIsNone(decide("bottom", self.BOTTOM, self.BOTTOM, self.TOP))

    def test_a_top_touch_gives_it_back_to_the_game_gamescope_shows(self):
        self.assertEqual(self.TOP, decide("top", self.BOTTOM, self.BOTTOM, self.TOP))
        self.assertEqual(769, decide("top", self.BOTTOM, self.BOTTOM, None))
        self.assertEqual(769, decide("top", self.BOTTOM, self.BOTTOM, self.BOTTOM))
        self.assertIsNone(decide("top", self.BOTTOM, self.TOP, self.TOP))   # gamescope's own value stays

    def test_gamescope_moving_focus_to_a_game_is_undone_but_steams_menu_is_left(self):
        self.assertEqual(self.BOTTOM, decide("changed", self.BOTTOM, self.TOP, self.TOP))
        self.assertIsNone(decide("changed", self.BOTTOM, 769, 769))
        self.assertIsNone(decide("changed", self.BOTTOM, self.BOTTOM, self.TOP))   # its own write
        self.assertIsNone(decide("changed", self.BOTTOM, None, None))

    def test_the_top_screen_keeps_the_top_games_touch_mode(self):
        # Chill with You on top clicks (1); Cast n Chill on the bottom has touch disabled (5).
        self.assertIsNone(touch_mode(self.BOTTOM, self.TOP, 1, 1))     # the top game has it: Steam's own
        self.assertEqual(1, touch_mode(self.BOTTOM, self.BOTTOM, 4, 1))  # Steam's switch undone
        self.assertIsNone(touch_mode(self.BOTTOM, self.BOTTOM, 1, 1))  # its own write
        self.assertIsNone(touch_mode(self.BOTTOM, 769, 4, 1))          # Steam's menu keeps its own
        self.assertEqual(6, touch_mode(self.BOTTOM, self.BOTTOM, 4, 6))
        self.assertEqual(1, touch_mode(self.BOTTOM, self.BOTTOM, 5, None))  # nothing learnt: left clicks

    def test_a_top_game_with_touch_disabled_still_takes_a_touch_back(self):
        # Cast n Chill on top has touch disabled (5): left clicks there while the bottom has the controller.
        self.assertEqual(1, touch_mode(self.BOTTOM, self.BOTTOM, 5, 5))
        self.assertIsNone(touch_mode(self.BOTTOM, self.BOTTOM, 1, 5))

    def test_the_top_mode_counts_once_the_focus_rests_on_the_top_game(self):
        top = TopMode(self.BOTTOM, self.TOP, 0.0)
        self.assertIsNone(top.see(self.TOP, 4, 1.0))       # Steam's menu's mode, not yet the game's
        self.assertEqual(5, top.see(self.TOP, 5, 3.5))
        top.see(769, 4, 10.0)                              # the Steam button's menu
        self.assertEqual(5, top.see(self.TOP, 4, 12.0))    # closed: the focus is back with the menu's mode
        self.assertEqual(5, top.see(self.BOTTOM, 1, 12.1))  # this helper took it on the next event
        self.assertEqual(5, top.see(self.BOTTOM, 1, 30.0))  # the bottom game never counts
        top.see(self.TOP, 1, 31.0)                         # a top touch; Steam then writes the game's mode
        self.assertEqual(6, top.see(self.TOP, 6, 34.5))

    def test_the_game_runs_while_steams_reaper_for_it_does(self):
        # 0.8.0 hands Proton to a process of its own, so the watched pid ends at once; the reaper stays.
        with tempfile.TemporaryDirectory() as proc:
            def process(pid, *args):
                os.makedirs(os.path.join(proc, str(pid)))
                with open(os.path.join(proc, str(pid), "cmdline"), "wb") as f:
                    f.write(b"\0".join(a.encode() for a in args) + b"\0")
            process(10, "/x/steamrtarm64/reaper", "SteamLaunch", "AppId=3483740", "--", "/x/proton", "waitforexitandrun")
            process(11, "python3", "/x/proton", "waitforexitandrun", "AppId=1794680")
            os.makedirs(os.path.join(proc, "self"))
            self.assertTrue(PAD["reaper_runs"](3483740, proc))
            self.assertFalse(PAD["reaper_runs"](1794680, proc))   # only after the reaper's "--"
            process(12, "/x/steamrtarm64/reaper", "SteamLaunch", "AppId=1794680", "--", "/x/proton")
            self.assertTrue(PAD["reaper_runs"](1794680, proc))
        source = (BIN / "droiddeck-pad-follow").read_text()
        self.assertIn("while alive(watch) or reaper_runs(app):", source)

    def test_the_reapers_signal_hands_the_controller_back(self):
        # Steam's reaper ends what a game left running with SIGINT; a newer helper uses SIGUSR1.
        source = (BIN / "droiddeck-pad-follow").read_text()
        self.assertIn("signal.signal(signal.SIGINT, stop)", source)
        self.assertIn("os.kill(old, signal.SIGUSR1)", source)
        with self.assertRaises(PAD["Stop"]):
            PAD["stop"](2, None)


if __name__ == "__main__":
    unittest.main()
