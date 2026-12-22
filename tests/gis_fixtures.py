from osgeo import gdal, osr
import os, struct
gdal.UseExceptions()
osr.UseExceptions()
path="build/gis-fixtures"
os.makedirs(path,exist_ok=True)
for epsg in [4326,32618,3114,3115,3116,3117,3118,9377,3857]:
    sr=osr.SpatialReference()
    sr.ImportFromEPSG(epsg)
    x,y=((-74,4) if epsg==4326 else (500000,0) if epsg==32618 else (5000000,2000000) if epsg==9377 else (0,0) if epsg==3857 else (1000000,1000000))
    scale=.001 if epsg==4326 else 5
    dtype=gdal.GDT_Byte if epsg==4326 else gdal.GDT_UInt16
    f=path+'/'+str(epsg)+'.tif'
    ds=gdal.GetDriverByName('GTiff').Create(f,32,32,1,dtype,options=['COMPRESS=DEFLATE','PREDICTOR=2','TILED=YES'])
    ds.SetProjection(sr.ExportToWkt())
    ds.SetGeoTransform([x,scale,0,y,0,-scale])
    ds.GetRasterBand(1).WriteRaster(0,0,32,32,bytes(range(256))*4 if dtype==1 else b''.join(struct.pack('<H',i*257) for i in range(256))*4)
    ds=None
    if epsg==4326:
        gdal.Translate(path+'/map.pdf',f,format='PDF',creationOptions=['MARGIN=12','GEO_ENCODING=ISO32000'])
        print(gdal.Open(path+'/map.pdf').GetGeoTransform())
