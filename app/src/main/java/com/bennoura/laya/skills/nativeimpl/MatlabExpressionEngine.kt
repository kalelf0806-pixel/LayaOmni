package com.bennoura.laya.skills.nativeimpl

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import kotlin.math.*

/** Évaluateur MATLAB-like déterministe, Kotlin pur et hors ligne. */
object MatlabExpressionEngine {
    sealed interface Value
    data class Scalar(val value: Double) : Value
    data class Matrix(val rows: List<List<Double>>) : Value {
        val rowCount get() = rows.size
        val columnCount get() = rows.firstOrNull()?.size ?: 0
        init {
            require(rows.isNotEmpty() && rows.first().isNotEmpty()) { "Matrice vide." }
            require(rows.all { it.size == rows.first().size }) { "Matrice non rectangulaire." }
            require(rows.flatten().all(Double::isFinite)) { "Résultat numérique non fini." }
        }
        operator fun get(r: Int,c: Int)=rows[r][c]
    }

    fun evaluate(source:String):Value {
        require(source.length<=20_000){"Expression trop longue (20 000 caractères maximum)."}
        val text=source.trim().replace('×','*').replace('÷','/')
            .replace(Regex("(?i)^(calcule|calculer|résous|resous|évalue|evalue)\\s+"),"")
        require(text.isNotBlank()){"Expression vide."}
        val vars=linkedMapOf<String,Value>();var result:Value=Scalar(0.0)
        splitStatements(text).forEach { s ->
            val at=assignmentIndex(s)
            result=if(at>=0){val name=s.substring(0,at).trim()
                require(name.matches(Regex("[A-Za-z][A-Za-z0-9_]*"))){"Nom de variable invalide : $name"}
                parse(s.substring(at+1),vars).also{vars[name]=it}
            }else parse(s,vars)
        }
        return result
    }

    fun toMarkdown(v:Value):String=when(v){
        is Scalar->"**Résultat :** ${fmt(v.value)}"
        is Matrix->buildString{
            append("| ").append((1..v.columnCount).joinToString(" | "){"C$it"}).append(" |\n")
            append("| ").append((1..v.columnCount).joinToString(" | "){"---"}).append(" |\n")
            v.rows.forEach{append("| ").append(it.joinToString(" | "){fmt(it)}).append(" |\n")}
        }.trimEnd()
    }
    private fun fmt(x:Double):String {
        if (abs(x) < 1e-12) return "0"
        return BigDecimal.valueOf(x)
            .round(MathContext(8, RoundingMode.HALF_UP))
            .stripTrailingZeros()
            .toPlainString()
    }

    private fun splitStatements(s:String):List<String>{
        val out=mutableListOf<String>();var p=0;var b=0;var start=0
        s.forEachIndexed{i,c->when(c){'('->p++;')'->p--; '['->b++;']'->b--}
            require(p>=0&&b>=0){"Parenthèses/crochets déséquilibrés."}
            if(c==';'&&p==0&&b==0){out+=s.substring(start,i).trim();start=i+1}}
        require(p==0&&b==0){"Parenthèses/crochets non fermés."}
        out+=s.substring(start).trim();return out.filter{it.isNotBlank()}
    }
    private fun assignmentIndex(s:String):Int{
        var p=0;var b=0
        s.forEachIndexed{i,c->when(c){'('->p++;')'->p--; '['->b++;']'->b--}
            if(c=='='&&p==0&&b==0&&s.getOrNull(i-1) !in listOf('<','>','!','=')&&s.getOrNull(i+1)!='=')return i}
        return -1
    }
    private enum class K{NUM,ID,OP,LP,RP,LB,RB,COMMA,SEMI,TRANS,END}
    private data class Tok(val k:K,val s:String)
    private fun lex(s:String):List<Tok>{
        val out=mutableListOf<Tok>();var i=0
        while(i<s.length){val c=s[i]
            if(c.isWhitespace()){i++;continue}
            if(c=='.'&&s.getOrNull(i+1) in listOf('*','/','^')){out+=Tok(K.OP,s.substring(i,i+2));i+=2;continue}
            if(c.isDigit()||(c=='.'&&s.getOrNull(i+1)?.isDigit()==true)){
                val st=i;while(i<s.length&&(s[i].isDigit()||s[i]=='.'))i++
                if(i<s.length&&s[i] in "eE"){i++;if(i<s.length&&s[i] in "+-")i++;val e=i;while(i<s.length&&s[i].isDigit())i++;require(i>e){"Exposant invalide."}}
                val n=s.substring(st,i);require(n.count{it=='.'}<=1){"Nombre invalide : $n"};out+=Tok(K.NUM,n);continue}
            if(c.isLetter()||c=='_'){val st=i++;while(i<s.length&&(s[i].isLetterOrDigit()||s[i]=='_'))i++;out+=Tok(K.ID,s.substring(st,i));continue}
            out+=when(c){'('->Tok(K.LP,"(");')'->Tok(K.RP,")");'['->Tok(K.LB,"[");']'->Tok(K.RB,"]");','->Tok(K.COMMA,",");';'->Tok(K.SEMI,";");'\''->Tok(K.TRANS,"'");'+','-','*','/','^','\\'->Tok(K.OP,c.toString());else->error("Caractère non pris en charge : '$c'")}
            i++
        };out+=Tok(K.END,"");return out
    }
    private class Parser(private val t:List<Tok>,private val vars:Map<String,Value>){
        var p=0;private fun peek()=t[p];private fun take()=t[p++]
        private fun accept(k:K,s:String?=null)=if(peek().k==k&&(s==null||peek().s==s)){p++;true}else false
        private fun need(k:K,msg:String){require(accept(k)){msg}}
        fun parse():Value{val v=expr(0);require(peek().k==K.END){"Jeton inattendu : ${peek().s}"};return v}
        private fun expr(min:Int):Value{
            var a=prefix()
            while(true){
                if(accept(K.TRANS)){a=transpose(a);continue}
                if(peek().k!=K.OP)break
                val op=peek().s
                val bp=when(op){"+","-"->20 to 21;"*","/","\\",".*","./"->40 to 41;"^",".^"->60 to 60;else->break}
                if(bp.first<min)break
                take();a=apply(op,a,expr(bp.second))
            };return a
        }
        private fun prefix():Value{
            if(accept(K.OP,"+"))return expr(70)
            if(accept(K.OP,"-"))return scale(expr(70),-1.0)
            if(accept(K.LP)){val v=expr(0);need(K.RP,"Parenthèse fermante manquante.");return v}
            if(accept(K.LB))return matrixLiteral()
            if(peek().k==K.NUM)return Scalar(take().s.toDouble())
            if(peek().k==K.ID){val name=take().s
                if(name.equals("pi",true))return Scalar(PI);if(name=="e")return Scalar(E)
                if(accept(K.LP)){val args=mutableListOf<Value>();if(!accept(K.RP)){args+=expr(0);while(accept(K.COMMA))args+=expr(0);need(K.RP,"Parenthèse manquante après $name.")};return function(name.lowercase(),args)}
                return vars[name]?:error("Variable inconnue : $name")
            };error("Expression attendue près de '${peek().s}'.")
        }
        private fun matrixLiteral():Value{
            val rows=mutableListOf<List<Double>>();var row=mutableListOf<Double>()
            while(peek().k!=K.RB){val m=asMatrix(expr(0));require(m.rowCount==1){"Élément matriciel non scalaire."};row+=m.rows.single()
                when{accept(K.COMMA)->Unit;accept(K.SEMI)->{require(row.isNotEmpty()){"Ligne vide."};rows+=row;row=mutableListOf()};peek().k==K.RB->break;peek().k in setOf(K.NUM,K.ID,K.LP)->Unit;else->error("Séparateur matriciel attendu.")}}
            need(K.RB,"Crochet fermant manquant.");if(row.isNotEmpty())rows+=row
            require(rows.isNotEmpty()&&rows.all{it.size==rows.first().size}){"Dimensions de lignes incompatibles."}
            return Matrix(rows)
        }
    }
    private fun parse(s:String,v:Map<String,Value>)=Parser(lex(s),v).parse()
    private fun asMatrix(v:Value)=when(v){is Scalar->Matrix(listOf(listOf(v.value)));is Matrix->v}
    private fun scalar(v:Value):Double{val m=asMatrix(v);require(m.rowCount==1&&m.columnCount==1){"Scalaire requis."};return m[0,0]}
    private fun transpose(v:Value):Value=when(v){is Scalar->v;is Matrix->Matrix((0 until v.columnCount).map{c->(0 until v.rowCount).map{r->v[r,c]}})}
    private fun scale(v:Value,k:Double):Value=when(v){is Scalar->Scalar(v.value*k);is Matrix->Matrix(v.rows.map{r->r.map{it*k}})}
    private fun element(a:Value,b:Value,f:(Double,Double)->Double):Value{
        if(a is Scalar&&b is Scalar)return Scalar(f(a.value,b.value))
        val x=asMatrix(a);val y=asMatrix(b)
        val nr=when{x.rowCount==y.rowCount->x.rowCount;x.rowCount==1->y.rowCount;y.rowCount==1->x.rowCount;else->-1}
        val nc=when{x.columnCount==y.columnCount->x.columnCount;x.columnCount==1->y.columnCount;y.columnCount==1->x.columnCount;else->-1}
        require(nr>0&&nc>0){"Dimensions incompatibles pour l'opération élément par élément."}
        return Matrix((0 until nr).map{r->(0 until nc).map{c->f(x[if(x.rowCount==1)0 else r,if(x.columnCount==1)0 else c],y[if(y.rowCount==1)0 else r,if(y.columnCount==1)0 else c])}})
    }
    private fun apply(op:String,a:Value,b:Value):Value=when(op){
        "+","-"->element(a,b){x,y->if(op=="+")x+y else x-y}
        ".*"->element(a,b){x,y->x*y}
        "./"->element(a,b){x,y->require(y!=0.0){"Division par zéro."};x/y}
        ".^"->element(a,b){x,y->x.pow(y)}
        "*"->when{a is Scalar->scale(b,a.value);b is Scalar->scale(a,b.value);else->multiply(a as Matrix,b as Matrix)}
        "/"->if(b is Scalar){require(b.value!=0.0){"Division par zéro."};scale(a,1.0/b.value)}else rightDivide(asMatrix(a),asMatrix(b))
        "^"->power(a,scalar(b))
        "\\"->solve(asMatrix(a),asMatrix(b))
        else->error("Opérateur inconnu : $op")
    }
    private fun multiply(a:Matrix,b:Matrix):Matrix{
        require(a.columnCount==b.rowCount){"Dimensions incompatibles pour le produit matriciel."}
        return Matrix((0 until a.rowCount).map{r->(0 until b.columnCount).map{c->(0 until a.columnCount).sumOf{k->a[r,k]*b[k,c]}}})
    }
    private fun identity(n:Int)=Matrix((0 until n).map{r->(0 until n).map{c->if(r==c)1.0 else 0.0}})
    private fun power(v:Value,n:Double):Value{
        require(n.isFinite()&&n%1.0==0.0&&abs(n)<=64){"Exposant matriciel entier requis (-64..64)."}
        if(v is Scalar)return Scalar(v.value.pow(n))
        val a=v as Matrix;require(a.rowCount==a.columnCount){"Puissance matricielle : matrice carrée requise."}
        if(n<0)return power(inverse(a),-n)
        var r=identity(a.rowCount);var b=a;var e=n.toInt()
        while(e>0){if(e and 1==1)r=multiply(r,b);e=e ushr 1;if(e>0)b=multiply(b,b)};return r
    }
    private fun inverse(a:Matrix):Matrix{
        require(a.rowCount==a.columnCount){"inv exige une matrice carrée."}
        val n=a.rowCount;val m=Array(n){r->DoubleArray(2*n){c->when{c<n->a[r,c];c-n==r->1.0;else->0.0}}}
        for(c in 0 until n){var p=c;for(r in c+1 until n)if(abs(m[r][c])>abs(m[p][c]))p=r
            require(abs(m[p][c])>1e-12){"Matrice singulière : inverse impossible."}
            val tmp=m[c];m[c]=m[p];m[p]=tmp;val d=m[c][c];for(k in 0 until 2*n)m[c][k]/=d
            for(r in 0 until n)if(r!=c){val f=m[r][c];for(k in 0 until 2*n)m[r][k]-=f*m[c][k]}}
        return Matrix((0 until n).map{r->(0 until n).map{c->m[r][c+n]}})
    }
    private fun solve(a:Matrix,b:Matrix):Value{
        require(a.rowCount==a.columnCount&&b.rowCount==a.rowCount){"Dimensions incompatibles pour A \\\\ b."}
        return multiply(inverse(a),b)
    }
    private fun rightDivide(a:Matrix,b:Matrix):Matrix{
        require(b.rowCount==b.columnCount&&a.columnCount==b.columnCount){"Dimensions incompatibles pour A / B."}
        return transpose(solve(transpose(b) as Matrix,transpose(a) as Matrix)) as Matrix
    }
    private fun matrixNorm(a:Matrix):Double{
        if(a.rowCount==1||a.columnCount==1)return sqrt(a.rows.flatten().sumOf{it*it})
        val ata=multiply(transpose(a) as Matrix,a)
        var x=DoubleArray(ata.columnCount){1.0/sqrt(ata.columnCount.toDouble())}
        var eigen=0.0
        repeat(500){
            val y=DoubleArray(ata.rowCount){r->(0 until ata.columnCount).sumOf{c->ata[r,c]*x[c]}}
            val length=sqrt(y.sumOf{it*it});if(length<1e-15)return 0.0
            val next=DoubleArray(y.size){y[it]/length}
            val lambda=(0 until next.size).sumOf{r->next[r]*(0 until next.size).sumOf{c->ata[r,c]*next[c]}}
            if(abs(lambda-eigen)<1e-12*max(1.0,lambda)){eigen=lambda;x=next;return sqrt(max(0.0,eigen))}
            eigen=lambda;x=next
        }
        return sqrt(max(0.0,eigen))
    }
    private fun determinant(a:Matrix):Double{
        require(a.rowCount==a.columnCount){"det exige une matrice carrée."}
        val m=Array(a.rowCount){r->DoubleArray(a.columnCount){c->a[r,c]}};var d=1.0
        for(c in m.indices){var p=c;for(r in c+1 until m.size)if(abs(m[r][c])>abs(m[p][c]))p=r
            if(abs(m[p][c])<1e-12)return 0.0
            if(p!=c){val t=m[p];m[p]=m[c];m[c]=t;d=-d};val pivot=m[c][c];d*=pivot
            for(r in c+1 until m.size){val f=m[r][c]/pivot;for(k in c+1 until m.size)m[r][k]-=f*m[c][k]}}
        return d
    }
    private fun eigenvalues(a:Matrix):Matrix{
        require(a.rowCount==a.columnCount){"eig exige une matrice carrée."}
        val n=a.rowCount
        if(n==1)return Matrix(listOf(listOf(a[0,0])))
        if(n==2){
            val trace=a[0,0]+a[1,1]
            val determinant=a[0,0]*a[1,1]-a[0,1]*a[1,0]
            val discriminant=trace*trace-4.0*determinant
            require(discriminant>=-1e-10){"eig : la matrice possède des valeurs propres complexes."}
            val root=sqrt(max(0.0,discriminant))
            return Matrix(listOf(listOf((trace+root)/2.0),listOf((trace-root)/2.0)))
        }
        val m=Array(n){r->DoubleArray(n){c->a[r,c]}}
        val symmetric=(0 until n).all{r->(0 until n).all{c->abs(m[r][c]-m[c][r])<1e-10}}
        if(symmetric){
            for(iter in 0 until 100*n*n){
                var p=0;var q=1;var largest=0.0
                for(i in 0 until n)for(j in i+1 until n)if(abs(m[i][j])>largest){largest=abs(m[i][j]);p=i;q=j}
                if(largest<1e-12)break
                val app=m[p][p];val aqq=m[q][q];val apq=m[p][q]
                val tau=(aqq-app)/(2.0*apq)
                val t=if(tau>=0)1.0/(tau+sqrt(1.0+tau*tau)) else -1.0/(-tau+sqrt(1.0+tau*tau))
                val c=1.0/sqrt(1.0+t*t);val sn=t*c
                for(k in 0 until n)if(k!=p&&k!=q){
                    val mkp=m[k][p];val mkq=m[k][q]
                    m[k][p]=c*mkp-sn*mkq;m[p][k]=m[k][p]
                    m[k][q]=sn*mkp+c*mkq;m[q][k]=m[k][q]
                }
                m[p][p]=app-t*apq;m[q][q]=aqq+t*apq;m[p][q]=0.0;m[q][p]=0.0
            }
            return Matrix((0 until n).map{listOf(m[it][it])})
        }
        // Shifted real QR iteration for non-symmetric matrices. Complex
        // conjugate blocks are rejected if they do not reduce to real 1x1 blocks.
        for(iter in 0 until 3000){
            var lower=0.0
            for(r in 1 until n)for(c in 0 until r)lower=max(lower,abs(m[r][c]))
            if(lower<1e-9)break
            val aa=m[n-2][n-2];val bb=m[n-2][n-1];val cc=m[n-1][n-2];val dd=m[n-1][n-1]
            val delta=(aa-dd)/2.0;val rad=delta*delta+bb*cc
            val shift=if(rad>=0.0){val root=sqrt(rad);dd-(if(delta>=0)1.0 else -1.0)*bb*cc/(abs(delta)+root).coerceAtLeast(1e-15)}else dd
            val q=Array(n){DoubleArray(n)};val rr=Array(n){DoubleArray(n)}
            for(j in 0 until n){
                val v=DoubleArray(n){i->m[i][j]-(if(i==j)shift else 0.0)}
                for(k in 0 until j){val dot=(0 until n).sumOf{i->q[i][k]*v[i]};rr[k][j]=dot;for(i in 0 until n)v[i]-=dot*q[i][k]}
                val length=sqrt(v.sumOf{it*it});rr[j][j]=length
                if(length>1e-14)for(i in 0 until n)q[i][j]=v[i]/length else q[j][j]=1.0
            }
            for(i in 0 until n)for(j in 0 until n)m[i][j]=(0 until n).sumOf{k->rr[i][k]*q[k][j]}+(if(i==j)shift else 0.0)
        }
        val residual=(1 until n).maxOfOrNull{r->(0 until r).maxOfOrNull{c->abs(m[r][c])}?:0.0}?:0.0
        require(residual<1e-6){"eig : convergence réelle impossible (valeurs propres complexes ou convergence insuffisante)."}
        return Matrix((0 until n).map{listOf(m[it][it])})
    }
    private fun fft(v:Value):Matrix{
        val m=asMatrix(v);require(m.rowCount==1||m.columnCount==1){"fft attend un vecteur ligne ou colonne."}
        val x=if(m.rowCount==1)m.rows.single()else m.rows.map{it.single()}
        require(x.size<=4096){"fft limité à 4096 échantillons."}
        return Matrix(x.indices.map{k->var re=0.0;var im=0.0
            for(t in x.indices){val a=-2.0*PI*k*t/x.size;re+=x[t]*cos(a);im+=x[t]*sin(a)};listOf(re,im)})
    }
    private fun function(name:String,args:List<Value>):Value{
        fun unary(f:(Double)->Double)=element(args.single(),Scalar(0.0)){x,_->f(x)}
        return when(name){
            "eye","zeros","ones"->{require(args.size in 1..2){"$name attend une ou deux dimensions."}
                val r=scalar(args[0]).toInt();val c=if(args.size==2)scalar(args[1]).toInt()else r
                require(r in 1..512&&c in 1..512){"Dimensions hors limites (1..512)."}
                Matrix((0 until r).map{i->(0 until c).map{j->when(name){"eye"->if(i==j)1.0 else 0.0;"ones"->1.0;else->0.0}}})}
            "det"->Scalar(determinant(asMatrix(args.single())))
            "inv"->inverse(asMatrix(args.single()))
            "trace"->{val m=asMatrix(args.single());require(m.rowCount==m.columnCount){"trace exige une matrice carrée."};Scalar((0 until m.rowCount).sumOf{m[it,it]})}
            "eig"->eigenvalues(asMatrix(args.single()))
            "fft"->fft(args.single())
            "sum"->Scalar(asMatrix(args.single()).rows.flatten().sum())
            "mean"->Scalar(asMatrix(args.single()).rows.flatten().average())
            "std"->{val v=asMatrix(args.single()).rows.flatten();val m=v.average();val divisor=(v.size-1).coerceAtLeast(1);Scalar(sqrt(v.sumOf{(it-m).pow(2)}/divisor))}
            "min"->Scalar(asMatrix(args.single()).rows.flatten().minOrNull()!!)
            "max"->Scalar(asMatrix(args.single()).rows.flatten().maxOrNull()!!)
            "norm"->Scalar(matrixNorm(asMatrix(args.single())))
            "sqrt"->{require(args.size==1);unary{require(it>=0){"sqrt : argument négatif."};sqrt(it)}}
            "sin"->{require(args.size==1);unary(::sin)}
            "cos"->{require(args.size==1);unary(::cos)}
            "tan"->{require(args.size==1);unary(::tan)}
            "exp"->{require(args.size==1);unary(::exp)}
            "log"->{require(args.size==1);unary{require(it>0){"log : argument non positif."};ln(it)}}
            "log10"->{require(args.size==1);unary{require(it>0){"log10 : argument non positif."};log10(it)}}
            else->error("Fonction inconnue : $name")
        }
    }
}