// PROCESSOR: com.github.tnoalex.processor.kotlin.CompareDataObjectWithReferenceProcessor

// FILE: DataObject.kt
package compareDataObjectWithReference

data object DataObject(
    val prop1:String,
    val prop2:Int
)
// FILE: UseDataObject.kt
package compareDataObjectWithReference


fun useDataObjectWithReference(){
    val dobject = DataObject
    val rdobject = createInstanceViaReflection()
    println(dobject == rdobject)
    println(rdobject === dobject) // EXPECT: 1
}

fun createInstanceViaReflection(): DataObject {
    return (DataObject.javaClass.declaredConstructors[0].apply { isAccessible = true } as Constructor<DataObject>).newInstance()
}
// EXPECTATIONS:
// 1: CompareDataObjectWithReferenceIssue
//   affectedFiles:
//     - UseDataObject.kt
//   content: rdobject === dobject
//   leftPropertyFqName: rdobject
//   rightPropertyFqName: dobject
//   startColumn: 13
