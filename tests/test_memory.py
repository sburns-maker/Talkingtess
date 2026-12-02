import pathlib,tempfile,unittest
import memory
class NotesTests(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory()
        self.p=pathlib.Path(self.temp.name)
    def tearDown(self): self.temp.cleanup()
    def test_roundtrip(self):
        i=memory.add(self.p,"  My preferred coffee is black.  ")
        self.assertEqual(memory.list_notes(self.p),[{"id":i,"text":"My preferred coffee is black."}])
        self.assertIn("preferred coffee",memory.context(self.p))
        memory.remove(self.p,i)
        self.assertEqual(memory.list_notes(self.p),[])
    def test_validation(self):
        for value in [""," "*4,"a"*501,None]:
            with self.assertRaises(ValueError): memory.add(self.p,value)
        with self.assertRaises(ValueError): memory.remove(self.p,True)
    def test_bound(self):
        for _ in range(memory.MAX_NOTES): memory.add(self.p,"test")
        with self.assertRaises(ValueError): memory.add(self.p,"overflow")
if __name__=="__main__": unittest.main()
