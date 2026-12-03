package com.buildingscanner.core.recon

/**
 * Marching cubes lookup tables (the classic tables published by Paul Bourke,
 * as shipped with three.js). Generated file, do not edit by hand.
 *
 * Corner numbering used with these tables:
 * 0:(0,0,0) 1:(1,0,0) 2:(1,1,0) 3:(0,1,0) 4:(0,0,1) 5:(1,0,1) 6:(1,1,1) 7:(0,1,1)
 */
internal object McTables {
    /** For each of the 256 corner sign patterns, a 12 bit mask of the cube edges the surface crosses. */
    val EDGE_TABLE: IntArray = intArrayOf(
        0x0, 0x109, 0x203, 0x30a, 0x406, 0x50f, 0x605, 0x70c,
        0x80c, 0x905, 0xa0f, 0xb06, 0xc0a, 0xd03, 0xe09, 0xf00,
        0x190, 0x99, 0x393, 0x29a, 0x596, 0x49f, 0x795, 0x69c,
        0x99c, 0x895, 0xb9f, 0xa96, 0xd9a, 0xc93, 0xf99, 0xe90,
        0x230, 0x339, 0x33, 0x13a, 0x636, 0x73f, 0x435, 0x53c,
        0xa3c, 0xb35, 0x83f, 0x936, 0xe3a, 0xf33, 0xc39, 0xd30,
        0x3a0, 0x2a9, 0x1a3, 0xaa, 0x7a6, 0x6af, 0x5a5, 0x4ac,
        0xbac, 0xaa5, 0x9af, 0x8a6, 0xfaa, 0xea3, 0xda9, 0xca0,
        0x460, 0x569, 0x663, 0x76a, 0x66, 0x16f, 0x265, 0x36c,
        0xc6c, 0xd65, 0xe6f, 0xf66, 0x86a, 0x963, 0xa69, 0xb60,
        0x5f0, 0x4f9, 0x7f3, 0x6fa, 0x1f6, 0xff, 0x3f5, 0x2fc,
        0xdfc, 0xcf5, 0xfff, 0xef6, 0x9fa, 0x8f3, 0xbf9, 0xaf0,
        0x650, 0x759, 0x453, 0x55a, 0x256, 0x35f, 0x55, 0x15c,
        0xe5c, 0xf55, 0xc5f, 0xd56, 0xa5a, 0xb53, 0x859, 0x950,
        0x7c0, 0x6c9, 0x5c3, 0x4ca, 0x3c6, 0x2cf, 0x1c5, 0xcc,
        0xfcc, 0xec5, 0xdcf, 0xcc6, 0xbca, 0xac3, 0x9c9, 0x8c0,
        0x8c0, 0x9c9, 0xac3, 0xbca, 0xcc6, 0xdcf, 0xec5, 0xfcc,
        0xcc, 0x1c5, 0x2cf, 0x3c6, 0x4ca, 0x5c3, 0x6c9, 0x7c0,
        0x950, 0x859, 0xb53, 0xa5a, 0xd56, 0xc5f, 0xf55, 0xe5c,
        0x15c, 0x55, 0x35f, 0x256, 0x55a, 0x453, 0x759, 0x650,
        0xaf0, 0xbf9, 0x8f3, 0x9fa, 0xef6, 0xfff, 0xcf5, 0xdfc,
        0x2fc, 0x3f5, 0xff, 0x1f6, 0x6fa, 0x7f3, 0x4f9, 0x5f0,
        0xb60, 0xa69, 0x963, 0x86a, 0xf66, 0xe6f, 0xd65, 0xc6c,
        0x36c, 0x265, 0x16f, 0x66, 0x76a, 0x663, 0x569, 0x460,
        0xca0, 0xda9, 0xea3, 0xfaa, 0x8a6, 0x9af, 0xaa5, 0xbac,
        0x4ac, 0x5a5, 0x6af, 0x7a6, 0xaa, 0x1a3, 0x2a9, 0x3a0,
        0xd30, 0xc39, 0xf33, 0xe3a, 0x936, 0x83f, 0xb35, 0xa3c,
        0x53c, 0x435, 0x73f, 0x636, 0x13a, 0x33, 0x339, 0x230,
        0xe90, 0xf99, 0xc93, 0xd9a, 0xa96, 0xb9f, 0x895, 0x99c,
        0x69c, 0x795, 0x49f, 0x596, 0x29a, 0x393, 0x99, 0x190,
        0xf00, 0xe09, 0xd03, 0xc0a, 0xb06, 0xa0f, 0x905, 0x80c,
        0x70c, 0x605, 0x50f, 0x406, 0x30a, 0x203, 0x109, 0x0,
    )

    /**
     * For each pattern, up to five triangles as edge numbers; 16 entries per pattern, -1 ends the list.
     * Stored as one character per entry ('x' is -1, '0'..'9','a','b' are 0..11).
     */
    val TRI_TABLE: ByteArray = decode(
        "xxxxxxxxxxxxxxxx083xxxxxxxxxxxxx019xxxxxxxxxxxxx183981xxxxxxxxxx" +
        "12axxxxxxxxxxxxx08312axxxxxxxxxx92a029xxxxxxxxxx2832a8a98xxxxxxx" +
        "3b2xxxxxxxxxxxxx0b28b0xxxxxxxxxx19023bxxxxxxxxxx1b219b98bxxxxxxx" +
        "3a1ba3xxxxxxxxxx0a108a8baxxxxxxx3903b9ba9xxxxxxx98aa8bxxxxxxxxxx" +
        "478xxxxxxxxxxxxx430734xxxxxxxxxx019847xxxxxxxxxx419471731xxxxxxx" +
        "12a847xxxxxxxxxx34730412axxxxxxx92a902847xxxxxxx2a9297273794xxxx" +
        "8473b2xxxxxxxxxxb47b24204xxxxxxx90184723bxxxxxxx47b94b9b2921xxxx" +
        "3a13ba784xxxxxxx1ba14b1047b4xxxx47890b9bab03xxxx47b4b99baxxxxxxx" +
        "954xxxxxxxxxxxxx954083xxxxxxxxxx054150xxxxxxxxxx854835315xxxxxxx" +
        "12a954xxxxxxxxxx30812a495xxxxxxx52a542402xxxxxxx2a5325354348xxxx" +
        "95423bxxxxxxxxxx0b208b495xxxxxxx05401523bxxxxxxx21525828b485xxxx" +
        "a3ba13954xxxxxxx4950818a18baxxxx54050b5bab03xxxx54858aa8bxxxxxxx" +
        "978579xxxxxxxxxx930953573xxxxxxx078017157xxxxxxx153357xxxxxxxxxx" +
        "978957a12xxxxxxxa12950530573xxxx802825857a52xxxx2a5253357xxxxxxx" +
        "7957893b2xxxxxxx95797292027bxxxx23b018178157xxxxb21b17715xxxxxxx" +
        "958857a13a3bxxxx5705097b010aba0xba0b03a50807570xba57b5xxxxxxxxxx" +
        "a65xxxxxxxxxxxxx0835a6xxxxxxxxxx9015a6xxxxxxxxxx1831985a6xxxxxxx" +
        "165261xxxxxxxxxx165126308xxxxxxx965906026xxxxxxx598582526328xxxx" +
        "23ba65xxxxxxxxxxb08b20a65xxxxxxx01923b5a6xxxxxxx5a61929b298bxxxx" +
        "63b653513xxxxxxx08b0b50515b6xxxx3b6036065059xxxx65969bb98xxxxxxx" +
        "5a6478xxxxxxxxxx43047365axxxxxxx1905a6847xxxxxxxa65197173794xxxx" +
        "612651478xxxxxxx125526304347xxxx847905065026xxxx739794329596269x" +
        "3b2784a65xxxxxxx5a647242027bxxxx01947823b5a6xxxx9219b294b7b45a6x" +
        "8473b53515b6xxxx51b5b610b7b404bx059065036b63847x65969b4797b9xxxx" +
        "a4964axxxxxxxxxx4a649a083xxxxxxxa01a60640xxxxxxx83181686461axxxx" +
        "149124264xxxxxxx308129249264xxxx024426xxxxxxxxxx832824426xxxxxxx" +
        "a49a64b23xxxxxxx08228b49a4a6xxxx3b201606461axxxx64161a48121b8b1x" +
        "964936913b63xxxx8b1810b61914641x3b6360064xxxxxxx648b68xxxxxxxxxx" +
        "7a678a89axxxxxxx0730a709a67axxxxa671a7178180xxxxa67a71173xxxxxxx" +
        "126168189867xxxx269291679093739x780706602xxxxxxx732672xxxxxxxxxx" +
        "23ba68a89867xxxx20727b09767a9a7x1801781a767a23bxb21b17a61671xxxx" +
        "896867916b63136x091b67xxxxxxxxxx7807063b0b60xxxx7b6xxxxxxxxxxxxx" +
        "76bxxxxxxxxxxxxx308b76xxxxxxxxxx019b76xxxxxxxxxx819831b76xxxxxxx" +
        "a126b7xxxxxxxxxx12a3086b7xxxxxxx2902a96b7xxxxxxx6b72a3a83a98xxxx" +
        "723627xxxxxxxxxx708760620xxxxxxx276237019xxxxxxx162186198876xxxx" +
        "a76a17137xxxxxxxa7617a187108xxxx03707a0a96a7xxxx76a7a88a9xxxxxxx" +
        "684b86xxxxxxxxxx36b306046xxxxxxx86b846901xxxxxxx946963931b36xxxx" +
        "6846b82a1xxxxxxx12a30b06b046xxxx4b846b0292a9xxxxa93a32943b36463x" +
        "823842462xxxxxxx042462xxxxxxxxxx190234246438xxxx194142246xxxxxxx" +
        "8138618466a1xxxxa10a06604xxxxxxx4634386a3039a93xa946a4xxxxxxxxxx" +
        "49576bxxxxxxxxxx083495b76xxxxxxx50154076bxxxxxxxb76834354315xxxx" +
        "954a1276bxxxxxxx6b712a083495xxxx76b54a42a402xxxx348354325a52b76x" +
        "723762549xxxxxxx954086062687xxxx362376150540xxxx628687218485158x" +
        "954a16176137xxxx16a176107870954x40a4a503a6a737ax76a7a854a48axxxx" +
        "6956b9b89xxxxxxx36b063056095xxxx0b805b01556bxxxx6b3635531xxxxxxx" +
        "12a95b9b8b56xxxx0b306b09656912axb85b56805a52025x6b36352a3a53xxxx" +
        "589528562382xxxx956960062xxxxxxx158180568382628x156216xxxxxxxxxx" +
        "13616a386569896xa10a06950560xxxx03856axxxxxxxxxxa56xxxxxxxxxxxxx" +
        "b5a75bxxxxxxxxxxb5ab75830xxxxxxx5b75ab190xxxxxxxa75ab7981831xxxx" +
        "b12b71751xxxxxxx08312717572bxxxx9759279022b7xxxx75272b592328982x" +
        "25a235375xxxxxxx820852875a25xxxx9015a35373a2xxxx982921872a25752x" +
        "135375xxxxxxxxxx087071175xxxxxxx903935537xxxxxxx987597xxxxxxxxxx" +
        "5845a8ab8xxxxxxx5045b05abb30xxxx01984a8aba45xxxxab4a45b34941314x" +
        "2512852b8458xxxx04b0b345b2b151bx0250592b5458b85x9452b3xxxxxxxxxx" +
        "25a352345384xxxx5a2524420xxxxxxx3a235a385458019x5a2524192942xxxx" +
        "845853351xxxxxxx045105xxxxxxxxxx845853905035xxxx945xxxxxxxxxxxxx" +
        "4b749b9abxxxxxxx0834979b79abxxxx1ab1b414074bxxxx3143481a474bab4x" +
        "4b79b492b912xxxx9749b791b2b1083xb74b42240xxxxxxxb74b42834324xxxx" +
        "29a279237749xxxx9a7974a27870207x37a3a274a1a040ax1a2874xxxxxxxxxx" +
        "491417713xxxxxxx491417081871xxxx403743xxxxxxxxxx487xxxxxxxxxxxxx" +
        "9a8ab8xxxxxxxxxx30939bb9axxxxxxx01a0a88abxxxxxxx31ab3axxxxxxxxxx" +
        "12b1b99b8xxxxxxx30939b1292b9xxxx02b80bxxxxxxxxxx32bxxxxxxxxxxxxx" +
        "23828aa89xxxxxxx9a2092xxxxxxxxxx23828a0181a8xxxx1a2xxxxxxxxxxxxx" +
        "138918xxxxxxxxxx091xxxxxxxxxxxxx038xxxxxxxxxxxxxxxxxxxxxxxxxxxxx"
    )

    private fun decode(s: String): ByteArray = ByteArray(s.length) { i ->
        when (val c = s[i]) {
            'x' -> -1
            in '0'..'9' -> (c - '0').toByte()
            else -> (c - 'a' + 10).toByte()
        }
    }
}
