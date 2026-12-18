package sky.stratum

internal const val defaultSsf="requires 1.4.5\nload input.fit\npm \$T*0.5\nsave result\nclose\n"
internal val externalSsf=setOf("pyscript","starnet","seqstarnet","online","cdg")
internal fun ssfCommands(lines:List<String>)=lines.associate { it.substringBefore('\t').lowercase() to it.substringAfter('\t') }

// Early diagnostics for common desktop scripts. Only trusted projects should be opened.
internal fun checkSsf(source:String,commands:Map<String,String>){
    require(source.isNotBlank()&&source.length<=1048576&&'\u0000' !in source){"SSF · 1 MiB"}
    var depth=0
    val absolute=Regex("""(?:^|[\s="'$])(?:/|~|[A-Za-z]:/|[a-z]+://)""")
    val parts=Regex("""\s+""")
    var count=0
    source.lineSequence().forEachIndexed {index,line->
        val text=line.trim()
        if(text.isEmpty()||text.startsWith('#'))return@forEachIndexed
        val words=text.split(parts,limit=2)
        val name=words[0].lowercase()
        val args=words.getOrElse(1){""}
        val where="SSF · L"+(index+1)+" · "+words[0]
        require(name in commands){"$where ?"}
        require(name !in externalSsf&&!args.contains("-localasnet",true)&&
            !(name=="set"&&args.contains("-import",true))){"$where · offline"}
        // Between image operands, even a slash directly after a closing $ is division.
        if(name=="pm")require(!Regex("""(?:^|[ (,+*=])[$][/~]""").containsMatchIn(args)){"$where · relative path"}
        val paths=if(name=="pm")args.replace(Regex("""(?<=[A-Za-z0-9_$)])\s*/\s*(?=[A-Za-z0-9_$(])""")," * ")else args
        require('\\' !in args&&!absolute.containsMatchIn(paths)&&"//" !in args){"$where · relative path"}
        fun resolve(path:String):Int{
            var n=depth
            for(part in path.split('/')){
                when(part){
                    "", "." -> Unit
                    ".." -> n--
                    else -> {require(".." !in part){"$where · path"};n++}
                }
                require(n>=0){"$where · ../"}
            }
            return n
        }
        if(name=="cd"){
            val path=args.removeSurrounding("\"").removeSurrounding("'")
            require(path.isNotBlank()&&'$' !in path&&'"' !in path&&'\'' !in path){"$where · cd"}
            depth=resolve(path)
        }else if(".." in args){
            for(token in args.split(parts))if(".." in token){
                resolve(token.substringAfter('=').trim('"','\''))
            }
        }
        count++
    }
    require(count>0){"SSF ?"}
}
