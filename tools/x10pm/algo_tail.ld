/* Link script for algo_tail.S: places the tail in the X10PM libAlgoInterface code cave and
   defines the absolute targets inside the stock lib (md5 bf6e4895134819d1513ca28ce9dad15d). */
JOIN_NEXT   = 0xa5142c;  /* setMesheFilterParam: after join 0xa51428 */
GRAIN_BLOCK = 0xa50c10;  /* setMesheFilterParam: blackandwhite_HC_/positive grain block */
SKIP_NEXT   = 0xa540dc;  /* doFilterProcessV2: skip path */
PROCESS     = 0xa54200;  /* doFilterProcessV2: process path */
GET_FLOAT   = 0x515628;  /* metadata float getter */
KEY_GRAIN   = 0x1dcdb9;  /* "filter_grain_amount" */
SECTIONS
{
  . = 0x1657a40;         /* cave: 0x1657a30 (end of .plt) .. 0x1658000 */
  .text : { *(.text) }
  /DISCARD/ : { *(.note*) *(.comment) }
}
