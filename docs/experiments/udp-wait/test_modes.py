import unittest
import run


class ContextSwitchParsingTest(unittest.TestCase):
    def test_voluntary_and_involuntary_are_separate(self):
        self.assertEqual({'voluntary_ctxt_switches': 72, 'nonvoluntary_ctxt_switches': 3},
                         run.parse_switches('Name:\tFeedReceiver\nvoluntary_ctxt_switches:\t72\n'
                                            'nonvoluntary_ctxt_switches:\t3\n'))

    def test_missing_counter_is_not_silently_zero(self):
        with self.assertRaises(ValueError):
            run.parse_switches('voluntary_ctxt_switches: 1\n')


if __name__ == '__main__':
    unittest.main()
