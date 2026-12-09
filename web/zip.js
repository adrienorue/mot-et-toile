// JPEG files are already compressed. Store them directly in a standard ZIP.
export async function archive(files) {
  const table = Uint32Array.from({length:256}, (_, n) => {
    for (let i=0;i<8;i++) n = (n>>>1) ^ ((n&1) ? 0xedb88320 : 0);
    return n;
  });
  const body=[], directory=[];
  let offset=0, size=0;
  for (const [name,blob] of files) {
    const bytes=new Uint8Array(await blob.arrayBuffer());
    let crc=-1;
    for (const byte of bytes) crc=table[(crc^byte)&255]^(crc>>>8);
    const filename=new TextEncoder().encode(name);
    const header=new DataView(new ArrayBuffer(30));
    const central=new DataView(new ArrayBuffer(46));
    header.setUint32(0,0x04034b50,true);
    header.setUint16(4,20,true);
    header.setUint16(6,0x800,true);
    header.setUint16(12,33,true);
    header.setUint32(14,~crc,true);
    header.setUint32(18,bytes.length,true);
    header.setUint32(22,bytes.length,true);
    header.setUint16(26,filename.length,true);
    central.setUint32(0,0x02014b50,true);
    central.setUint16(4,20,true);
    new Uint8Array(central.buffer,6,26).set(new Uint8Array(header.buffer,4));
    central.setUint32(42,offset,true);
    body.push(header,filename,blob);
    directory.push(central,filename);
    offset+=30+filename.length+bytes.length;
    size+=46+filename.length;
  }
  const end=new DataView(new ArrayBuffer(22));
  end.setUint32(0,0x06054b50,true);
  end.setUint16(8,files.length,true);
  end.setUint16(10,files.length,true);
  end.setUint32(12,size,true);
  end.setUint32(16,offset,true);
  return new Blob([...body,...directory,end],{type:'application/zip'});
}
