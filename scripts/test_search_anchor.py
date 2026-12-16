"""SQLite regression against the SQL embedded in MessageDao (no profile or live database)."""
import re
import sqlite3
import unittest
from pathlib import Path

DAO = Path(__file__).resolve().parents[1] / "app/src/main/java/com/infoagent/data/db/MessageDao.kt"
SQL = re.search(r'@Query\("""\s*(WITH anchor AS .*?)"""\)\s*fun observeAnchorWindow',
                DAO.read_text(), re.S).group(1)

class SearchAnchorTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.db.executescript("""
        CREATE TABLE wechat_message (
          id INTEGER PRIMARY KEY, peer_id TEXT NOT NULL, ts INTEGER NOT NULL,
          app_source TEXT NOT NULL, source TEXT NOT NULL
        );
        CREATE INDEX ix_peer_ts ON wechat_message(peer_id, ts);
        """)
        self.db.executemany("INSERT INTO wechat_message VALUES (?, 'same-name', ?, 'wechat','notification')",
                            ((i, i // 4) for i in range(1, 3102)))
        self.db.executemany("INSERT INTO wechat_message VALUES (?, 'same-name', 8, ?, ?)",
                            [(5001, 'qq', 'notification'), (5002, 'wechat', 'paste'),
                             (5003, '', ''), (5004, 'wechat', 'notification')])
        self.db.execute("INSERT INTO wechat_message VALUES (5005, 'other-peer', 8, 'wechat','notification')")

    def tearDown(self):
        self.db.close()

    def ids(self, anchor, app="wechat", origin="notification", peer="same-name"):
        p = dict(anchorId=anchor, appSource=app, origin=origin, peer=peer)
        return [row[0] for row in self.db.execute(SQL, p)]

    def test_old_hit_gets_exact_bounded_scope_with_stable_timestamp_ties(self):
        self.assertNotIn(33, range(102, 3102))
        hits = self.ids(33)
        self.assertEqual(49, len(hits))
        self.assertEqual(33, hits[24])
        self.assertEqual([32, 33, 34, 35, 5004], [i for i in hits if i in (32, 33, 34, 35, 5004)])
        self.assertFalse({5001, 5002, 5003, 5005}.intersection(hits))

    def test_non_notification_is_exact_and_wrong_or_deleted_anchor_is_empty(self):
        self.assertEqual([5002], self.ids(5002, origin="paste"))
        self.assertEqual([5003], self.ids(5003, app="", origin=""))
        self.assertEqual([], self.ids(33, app="qq"))
        self.assertEqual([], self.ids(33, peer="other-peer"))
        self.db.execute("DELETE FROM wechat_message WHERE id = 33")
        self.assertEqual([], self.ids(33))

if __name__ == "__main__":
    unittest.main()
