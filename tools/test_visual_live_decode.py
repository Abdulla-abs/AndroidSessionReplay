import json
import struct
import unittest
import zlib
from visual_live_decode import chunks,decode

def chunk(kind,data):
    return struct.pack('>BBIII',kind,0,len(data),len(data),zlib.crc32(data))+data

class StreamTests(unittest.TestCase):
    def test_rejects_truncation_and_damage(self):
        raw=b'VSC2'+chunk(0,b'{}')+chunk(255,b'')
        self.assertEqual(list(chunks(raw)),[(0,b'{}'),(255,b'')])
        for n in range(len(raw)):
            with self.assertRaises((ValueError,zlib.error)):
                list(chunks(raw[:n]))
        damaged=bytearray(raw); damaged[18]^=1
        with self.assertRaises(ValueError): list(chunks(bytes(damaged)))

    def test_checkpoint_move_and_replace(self):
        styles=[['text','hello',None,None,1]]
        item=['a',0,0,0,20,20,-1,0]
        segment=[styles,[],[[0,[[0,[item]]],[{}]],[10,[[4,['a'],5,6]],None],[20,[[1,['a',0,8,8,28,28,-1,0]]],None]]]
        data=b'VSC2'+chunk(0,json.dumps({'screenWidthPx':100,'screenHeightPx':100}).encode())+chunk(1,json.dumps(segment).encode())+chunk(255,b'')
        result=decode(data)
        self.assertEqual([f['nodes'][0]['left'] for f in result['frames']],[0,5,8])
        segment[1]=[[0,0,0,20,20]]
        bad=b'VSC2'+chunk(0,b'{}')+chunk(1,json.dumps(segment).encode())+chunk(255,b'')
        with self.assertRaisesRegex(ValueError,'clip program'): decode(bad)

if __name__=='__main__': unittest.main()
