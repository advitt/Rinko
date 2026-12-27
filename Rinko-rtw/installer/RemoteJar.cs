using System;
using System.IO;
using System.Net;
using System.Runtime.Serialization;
using System.Runtime.Serialization.Json;
using System.Text.RegularExpressions;

// Download JARs only. The Windows kit supplies dependencies locally.
sealed class RemoteJar {
    const string Api="https://api.github.com/repos/advitt/Rinko/releases";
    const int Max=12*1024*1024;
    public string Name, Digest;
    public byte[] Bytes;
    [DataContract] sealed class Release {
        [DataMember(IsRequired=true)] public string tag_name {get;set;}
        [DataMember(IsRequired=true)] public bool draft {get;set;}
        [DataMember(IsRequired=true)] public string target_commitish {get;set;}
        [DataMember(IsRequired=true)] public Asset[] assets {get;set;}
    }
    [DataContract] sealed class Asset {
        [DataMember] public string name {get;set;}
        [DataMember] public string digest {get;set;}
        [DataMember] public string state {get;set;}
        [DataMember] public int size {get;set;}
        [DataMember] public long id {get;set;}
    }
    static byte[] Get(string url,int limit,bool asset,bool redirect) {
        var request=(HttpWebRequest)WebRequest.Create(url);
        request.UserAgent="Rinko-Setup";
        request.Accept=asset ? "application/octet-stream" : "application/json";
        request.AllowAutoRedirect=false;
        request.Timeout=request.ReadWriteTimeout=15000;
        using (var response=(HttpWebResponse)request.GetResponse()) {
            if (redirect && response.StatusCode==HttpStatusCode.Found) {
                var location=response.Headers["Location"];
                if (location==null || !location.StartsWith("https://release-assets.githubusercontent.com/",StringComparison.Ordinal))
                    throw new IOException("Неверный адрес загрузки GitHub");
                return Get(location,limit,true,false);
            }
            if (response.StatusCode!=HttpStatusCode.OK || response.ContentLength>limit)
                throw new IOException("Не удалось скачать файл мода.");
            using (var input=response.GetResponseStream())
            using (var output=new MemoryStream()) {
                var block=new byte[32768];
                int n;
                while ((n=input.Read(block,0,block.Length))>0) {
                    if (output.Length+n>limit) throw new IOException("Размер JAR не совпадает");
                    output.Write(block,0,n);
                }
                return output.ToArray();
            }
        }
    }
    internal static RemoteJar Pinned(string name,string url,string digest) {
        ServicePointManager.SecurityProtocol=SecurityProtocolType.Tls12;
        return new RemoteJar {Name=name,Digest=digest,Bytes=Get(url,Max,true,url.StartsWith("https://github.com/",StringComparison.Ordinal))};
    }
    public static RemoteJar Load(string version) {
        // The standalone .NET Framework compiler otherwise defaults to legacy TLS.
        ServicePointManager.SecurityProtocol=SecurityProtocolType.Tls12;
        if (!Regex.IsMatch(version??"",@"\A[0-9][A-Za-z0-9.+-]{0,47}\z"))
            throw new IOException("Проверьте версию Rinko.");
        var name="rinko-"+version+".jar";
        using (var data=new MemoryStream(Get(Api+"?per_page=50",1024*1024,false,false))) {
            var rows=(Release[])new DataContractJsonSerializer(typeof(Release[])).ReadObject(data);
            foreach (var row in rows) {
                if (row.draft || (row.tag_name!=version && row.tag_name!="v"+version)) continue;
                if (row.target_commitish!="dev" && row.target_commitish!="main" &&
                    !Regex.IsMatch(row.target_commitish??"",@"\A[0-9a-fA-F]{40}\z")) continue;
                foreach (var file in row.assets) {
                    if (file.name!=name || file.state!="uploaded" || file.id<=0 || file.size<1 || file.size>Max ||
                        !Regex.IsMatch(file.digest??"",@"\Asha256:[a-f0-9]{64}\z")) continue;
                    var url="https://github.com/advitt/Rinko/releases/download/"+row.tag_name+"/"+name;
                    var bytes=Get(url,file.size,true,true);
                    if (file.size!=bytes.Length) throw new IOException("Размер JAR не совпадает");
                    // Both installers verify the digest and fabric.mod.json before use.
                    return new RemoteJar {Name=name,Digest=file.digest.Substring(7),Bytes=bytes};
                }
            }
        }
        throw new IOException("Версии нет в релизах Rinko");
    }
}
