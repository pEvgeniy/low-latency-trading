"""Deterministic parsing checks; no sockets, workload or global kernel state."""
import unittest
import run


class DiagnosticsParsingTest(unittest.TestCase):
    def test_absolute_nstat_including_zero(self):
        self.assertEqual({'UdpInErrors': 17, 'UdpRcvbufErrors': 0}, run.parse_nstat(
            '#kernel\nUdpInErrors 17 0.0\nUdpRcvbufErrors 0 0.0\n'))
        with self.assertRaises(ValueError):
            run.parse_nstat('UdpInErrors 1 0.0\n')

    def test_softnet_ignores_version_dependent_columns_and_keeps_cpus(self):
        self.assertEqual([[10, 2, 3], [16, 0, 1]], run.parse_softnet(
            '0000000a 00000002 00000003 deadbeef 0 99\n00000010 0 1 0\n'))

    def test_softnet_32bit_wrap_and_hotplug(self):
        self.assertEqual([[3, 2, 0]], run.softnet_delta([[0xfffffffe, 1, 5]], [[1, 3, 5]]))
        with self.assertRaises(ValueError):
            run.softnet_delta([[0, 0, 0]], [])

    def test_socket_identity_drops_and_queue(self):
        text = ('header\n'
                '1: 0100007F:C001 0100007F:C002 01 00000000:00000180 00:0 0 1000 0 7654 2 abc 27\n'
                '2: 0100007F:C002 0100007F:C001 01 00000000:00000000 00:0 0 1000 0 8765 2 abc 0\n')
        self.assertEqual({'inode': 7654, 'drops': 27, 'rx_queue': 384}, run.parse_socket(text, 49153))
        with self.assertRaises(ValueError):
            run.parse_socket(text, 123)
        with self.assertRaises(ValueError):
            run.parse_socket(text + text.splitlines()[1] + '\n', 49153)


if __name__ == '__main__':
    unittest.main()
