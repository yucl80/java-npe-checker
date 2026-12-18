package com.npechecker.callgraph;

import com.npechecker.model.MethodSignature;
import com.npechecker.model.MethodSignature.CallSite;
import com.npechecker.model.MethodSignature.MethodContext;
import org.apache.bcel.classfile.Field;
import org.apache.bcel.classfile.JavaClass;
import org.apache.bcel.classfile.Method;
import org.apache.bcel.generic.InstructionHandle;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 新版本 class 的只读索引：方法查找、继承关系、字段声明与字段写入点。
 * 调用边由外部模块提供，不属于本接口职责。
 */
public interface ClassRepository {

    record FieldWriteSite(MethodSignature method, InstructionHandle putFieldHandle, int lineNumber) {}

    record FieldDeclaration(Field field, JavaClass declaringClass, boolean packageNullMarked) {}

    record MethodDeclaration(Method method,
                             JavaClass declaringClass,
                             boolean packageNullMarked,
                             boolean packageParametersNonNull) {}

    MethodContext getMethodContext(MethodSignature signature);

    List<MethodContext> getMethodsInClass(String className);

    Map<MethodSignature, MethodContext> getAllMethods();

    boolean isSubtypeOf(String subtype, String supertype);

    List<CallSite> getCallers(MethodSignature callee);

    List<FieldWriteSite> getFieldWrites(String ownerClass, String fieldName);

    List<FieldWriteSite> getStaticFieldWrites(String ownerClass, String fieldName);

    List<MethodContext> getExternalCalleeContexts(MethodSignature caller, MethodSignature invokedTarget);

    Optional<Boolean> exceptionTypesMayMatch(String catchType, String thrownType);

    Optional<FieldDeclaration> getFieldDeclaration(String ownerClass,
                                                   String fieldName,
                                                   String fieldDescriptor);

    List<MethodDeclaration> getInheritedMethodDeclarations(MethodSignature signature);
}
